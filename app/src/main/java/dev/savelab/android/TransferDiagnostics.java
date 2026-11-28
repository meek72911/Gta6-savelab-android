package dev.savelab.android;

import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class TransferDiagnostics {
    enum Result { PASS, FAIL, UNVERIFIED }

    private static final int DISCOVERY = 1006;
    private static final int HIGH_DISCOVERY = 11006;
    private static final int HIGH_COMMAND = 11004;
    private static final int HIGH_DATA = 11005;
    private static final int PACKET_LIMIT = 4096;

    private final TransferOperation operation;
    private final Consumer<String> log;

    TransferDiagnostics(TransferOperation operation, Consumer<String> log) {
        this.operation = operation;
        this.log = log;
    }

    Result binding() throws IOException {
        boolean all = true;
        for (int family : new int[] {OsConstants.AF_INET, OsConstants.AF_INET6}) {
            for (int port : new int[] {1004, 1005, HIGH_COMMAND, HIGH_DATA}) {
                all &= bind(family, true, port);
            }
            for (int port : new int[] {DISCOVERY, HIGH_DISCOVERY, 0}) {
                all &= bind(family, false, port);
            }
        }
        return all ? Result.PASS : Result.FAIL;
    }

    private boolean bind(int family, boolean tcp, int port) throws IOException {
        operation.check();
        boolean ipv6 = family == OsConstants.AF_INET6;
        String label = (ipv6 ? "IPv6 " : "IPv4 ") + (tcp ? "TCP " : "UDP ")
                + (port == 0 ? "ephemeral" : port);
        FileDescriptor fd = null;
        try {
            fd = Os.socket(family, tcp ? OsConstants.SOCK_STREAM : OsConstants.SOCK_DGRAM, 0);
            Os.bind(fd, InetAddress.getByName(ipv6 ? "::" : "0.0.0.0"), port);
            if (tcp) {
                Os.listen(fd, 1);
            }
            log.accept("PASS " + label + " bound " + Os.getsockname(fd));
            return true;
        } catch (ErrnoException error) {
            log.accept("FAIL " + label + " errno=" + error.errno + " " + error.getMessage());
            return false;
        } finally {
            if (fd != null) {
                try {
                    Os.close(fd);
                } catch (ErrnoException error) {
                    log.accept("Socket close: " + error.getMessage());
                }
            }
        }
    }

    static final class Route {
        final Network network;
        final InetAddress local;
        final InetAddress broadcast;

        Route(Network network, InetAddress local, InetAddress broadcast) {
            this.network = network;
            this.local = local;
            this.broadcast = broadcast;
        }
    }

    static Route routeTo(ConnectivityManager connectivity, InetAddress target) throws IOException {
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(network);
            LinkProperties link = connectivity.getLinkProperties(network);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || link == null) {
                continue;
            }
            for (LinkAddress entry : link.getLinkAddresses()) {
                InetAddress local = entry.getAddress();
                int prefix = entry.getPrefixLength();
                if (!(local instanceof Inet4Address) || !local.isSiteLocalAddress() || local.equals(target)
                        || prefix < 1 || prefix > 30) {
                    continue;
                }
                InetAddress broadcast = Ps5Discovery.broadcastAddress((Inet4Address) local, prefix);
                if (!target.equals(broadcast) && broadcast.equals(
                        Ps5Discovery.broadcastAddress((Inet4Address) target, prefix))) {
                    return new Route(network, local, broadcast);
                }
            }
        }
        throw new IOException("The phone and the PS5 address must be on the same private Wi-Fi subnet.");
    }

    Result discovery(Route route, InetAddress target) throws IOException {
        boolean directed = tryDiscovery(route, target, target);
        boolean broadcast = tryDiscovery(route, target, route.broadcast);
        log.accept("Active discovery checks the PS5 as a target. Inbound source discovery is a separate test.");
        return directed && broadcast ? Result.PASS : Result.FAIL;
    }

    private boolean tryDiscovery(Route route, InetAddress target, InetAddress destination) throws IOException {
        try {
            return discoverOne(route, target, destination);
        } catch (IOException error) {
            operation.check();
            log.accept("FAIL Discovery to " + destination.getHostAddress() + ": " + error.getMessage());
            return false;
        }
    }

    private boolean discoverOne(Route route, InetAddress target, InetAddress destination) throws IOException {
        operation.check();
        try (DatagramSocket socket = new DatagramSocket(null);
             TransferOperation.Registration watched = operation.watch(socket)) {
            route.network.bindSocket(socket);
            socket.bind(new InetSocketAddress(route.local, 0));
            socket.setBroadcast(!target.equals(destination));
            byte[] request = Ps5Discovery.searchRequest();
            socket.send(new DatagramPacket(request, request.length, destination, DISCOVERY));
            String local = socket.getLocalAddress().getHostAddress() + ":" + socket.getLocalPort();
            log.accept("TX UDP " + local + " -> " + destination.getHostAddress() + ":" + DISCOVERY
                    + " (" + request.length + " bytes)");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline) {
                operation.check();
                socket.setSoTimeout((int) Math.max(1,
                        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
                DatagramPacket packet = new DatagramPacket(new byte[PACKET_LIMIT + 1], PACKET_LIMIT + 1);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException timeout) {
                    break;
                }
                if (!target.equals(packet.getAddress())) {
                    continue;
                }
                logPacket(packet, local);
                Ps5Discovery.Console console = Ps5Discovery.parseReply(packet);
                if (console != null) {
                    log.accept("PASS " + (target.equals(destination) ? "direct " : "broadcast ")
                            + "PS5 discovery. Firmware " + console.displayFirmware());
                    return true;
                }
            }
            log.accept("FAIL No valid reply from the selected PS5 in 3 seconds.");
            return false;
        }
    }

    Result observe(Route route, InetAddress target, boolean data) throws IOException {
        String sessionId = newSessionId();
        int high = data ? HIGH_DATA : HIGH_COMMAND;
        int fixed = data ? 1005 : 1004;
        try (ServerSocket highListener = tcpListener(route.local, high);
             TransferOperation.Registration watchHigh = operation.watch(highListener);
             ServerSocket fixedListener = tryTcpListener(route.local, fixed);
             TransferOperation.Registration watchFixed =
                     fixedListener == null ? null : operation.watch(fixedListener);
             ServerSocket commandControl = data ? tcpListener(route.local, HIGH_COMMAND) : null;
             TransferOperation.Registration watchCommand =
                     commandControl == null ? null : operation.watch(commandControl);
             DatagramSocket standard = tryDiscoveryListener(route, DISCOVERY);
             TransferOperation.Registration watchStandard = standard == null ? null : operation.watch(standard);
             DatagramSocket alternate = tryDiscoveryListener(route, HIGH_DISCOVERY);
             TransferOperation.Registration watchAlternate = alternate == null ? null : operation.watch(alternate)) {
            log.accept("Open PS5 Data Transfer and select SaveLab Port Test if listed. "
                    + "Listening up to 45 seconds. No TCP payload will be read or sent.");
            if (data) {
                log.accept("This test stops before authenticated transfer. A missing data connection is inconclusive.");
            }
            boolean advertised = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
            while (System.nanoTime() < deadline) {
                operation.check();
                advertised |= advertise(standard, route, target, sessionId);
                advertised |= advertise(alternate, route, target, sessionId);
                if (observeTcp(highListener, target)) {
                    return advertised ? Result.PASS : Result.UNVERIFIED;
                }
                if (observeTcp(fixedListener, target)) {
                    return advertised ? Result.FAIL : Result.UNVERIFIED;
                }
                if (observeTcp(commandControl, target)) {
                    log.accept("Command connection reached the phone. Continuing to the data phase requires "
                            + "the normal authenticated source engine. Stopped here.");
                    return Result.UNVERIFIED;
                }
            }
            log.accept(advertised ? "No TCP callback from the selected PS5."
                    : "No discovery advertisement was sent to the selected PS5.");
            return Result.UNVERIFIED;
        }
    }

    private static String newSessionId() {
        byte[] random = new byte[5];
        new SecureRandom().nextBytes(random);
        return "02" + hex(random, random.length);
    }

    private ServerSocket tcpListener(InetAddress local, int port) throws IOException {
        ServerSocket listener = new ServerSocket();
        try {
            listener.bind(new InetSocketAddress(local, port), 4);
            listener.setSoTimeout(100);
            log.accept("TCP listening on " + listener.getLocalSocketAddress());
            return listener;
        } catch (IOException error) {
            listener.close();
            throw error;
        }
    }

    private ServerSocket tryTcpListener(InetAddress local, int port) {
        try {
            return tcpListener(local, port);
        } catch (IOException error) {
            log.accept("TCP " + port + " control listener unavailable: " + error.getMessage());
            return null;
        }
    }

    private DatagramSocket tryDiscoveryListener(Route route, int port) throws IOException {
        DatagramSocket socket = new DatagramSocket(null);
        try {
            route.network.bindSocket(socket);
            socket.bind(new InetSocketAddress("0.0.0.0", port));
            socket.setSoTimeout(100);
            log.accept("UDP listening on " + socket.getLocalSocketAddress());
            return socket;
        } catch (IOException error) {
            socket.close();
            log.accept("UDP " + port + " listener unavailable: " + error.getMessage());
            return null;
        }
    }

    private boolean advertise(DatagramSocket socket, Route route, InetAddress target, String id)
            throws IOException {
        if (socket == null) {
            return false;
        }
        byte[] bytes = new byte[PACKET_LIMIT + 1];
        DatagramPacket packet = new DatagramPacket(bytes, bytes.length);
        try {
            socket.receive(packet);
        } catch (SocketTimeoutException timeout) {
            return false;
        }
        if (!target.equals(packet.getAddress()) || packet.getLength() > PACKET_LIMIT) {
            return false;
        }
        String local = "local UDP port " + socket.getLocalPort();
        logPacket(packet, local);
        String first = new String(bytes, 0, packet.getLength(), StandardCharsets.US_ASCII)
                .split("\n", 2)[0].trim();
        String base = "HTTP/1.1 200 Ok\nhost-id:" + id + "\nhost-request-port:" + HIGH_COMMAND
                + "\ndevice-discovery-protocol-version:00030010\n";
        String response;
        if (first.equals("SRCH * HTTP/1.1")) {
            response = base + "host-type:PS5\nhost-name:SaveLab Port Test\nsystem-version:14230000\n";
        } else if (first.equals("LAUNCH4 * HTTP/1.1")) {
            response = base + "host-network:0\nhost-address:00000000000000000000ffff"
                    + hex(route.local.getAddress(), 4) + "\n";
        } else {
            return false;
        }
        byte[] reply = response.getBytes(StandardCharsets.US_ASCII);
        socket.send(new DatagramPacket(reply, reply.length, target, packet.getPort()));
        log.accept("TX UDP " + local + " -> " + target.getHostAddress() + ":" + packet.getPort()
                + " host-request-port=" + HIGH_COMMAND + " hex=" + hex(reply, reply.length));
        return true;
    }

    private boolean observeTcp(ServerSocket listener, InetAddress target) throws IOException {
        if (listener == null) {
            return false;
        }
        try (Socket socket = listener.accept()) {
            if (!target.equals(socket.getInetAddress())) {
                return false;
            }
            log.accept("RX TCP " + socket.getRemoteSocketAddress() + " -> "
                    + socket.getLocalSocketAddress() + " closed before login or transfer.");
            return true;
        } catch (SocketTimeoutException timeout) {
            return false;
        }
    }

    private void logPacket(DatagramPacket packet, String local) {
        int length = packet.getLength();
        log.accept("RX UDP " + packet.getSocketAddress() + " -> " + local + " (" + length + " bytes)"
                + (length > PACKET_LIMIT ? " capture exceeded limit"
                : " hex=" + hex(packet.getData(), length)));
    }

    private static String hex(byte[] bytes, int length) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] output = new char[length * 2];
        for (int i = 0; i < length; i++) {
            int value = bytes[i] & 0xff;
            output[i * 2] = digits[value >>> 4];
            output[i * 2 + 1] = digits[value & 0x0f];
        }
        return new String(output);
    }
}
