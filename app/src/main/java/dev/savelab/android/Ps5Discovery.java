package dev.savelab.android;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class Ps5Discovery {
    private static final int PORT = 1006;
    private static final int MAX_REPLY_BYTES = 4096;
    private static final int MAX_CONSOLES = 32;
    private static final byte[] SEARCH =
            "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00030000\n"
                    .getBytes(StandardCharsets.US_ASCII);

    static byte[] searchRequest() {
        return SEARCH.clone();
    }
    private static final Pattern HOST_ID = Pattern.compile("[0-9a-fA-F]{12}");
    private static final Pattern FIRMWARE = Pattern.compile("[0-9a-fA-F]{8}");
    private static final List<String> FIELDS = Arrays.asList(
            "host-type", "host-id", "host-name", "system-version");

    static final class Console {
        final InetAddress address;
        final String hostId;
        final String name;
        final String firmware;
        final boolean standby;

        Console(InetAddress address, String hostId, String name, String firmware, boolean standby) {
            this.address = address;
            this.hostId = hostId;
            this.name = name;
            this.firmware = firmware;
            this.standby = standby;
        }

        String displayFirmware() {
            return firmware.substring(0, 2) + "." + firmware.substring(2, 4);
        }
    }

    static InetAddress parsePrivateAddress(String input) throws IOException {
        if (!input.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
            throw new IOException("Enter a private IPv4 address, such as 192.168.1.13.");
        }
        String[] segments = input.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < bytes.length; i++) {
            int value = Integer.parseInt(segments[i]);
            if (value > 255) {
                throw new IOException("Each part of the IPv4 address must be 0 through 255.");
            }
            bytes[i] = (byte) value;
        }
        InetAddress address = InetAddress.getByAddress(bytes);
        if (!address.isSiteLocalAddress()) {
            throw new IOException("Use the PS5's private IPv4 address from Connection Status.");
        }
        return address;
    }

    static InetAddress broadcastAddress(Inet4Address address, int prefixLength) throws IOException {
        byte[] broadcast = address.getAddress();
        for (int bit = prefixLength; bit < 32; bit++) {
            broadcast[bit / 8] |= 1 << (7 - bit % 8);
        }
        return InetAddress.getByAddress(broadcast);
    }

    static List<Console> find(DatagramSocket socket, InetAddress direct, List<InetAddress> broadcasts)
            throws IOException {
        Set<InetAddress> targets = new LinkedHashSet<>(broadcasts);
        if (direct != null) {
            targets = Collections.singleton(direct);
        }
        if (targets.isEmpty()) {
            throw new IOException("No private IPv4 Wi-Fi route is available.");
        }
        socket.setBroadcast(direct == null);
        for (InetAddress target : targets) {
            socket.send(new DatagramPacket(SEARCH, SEARCH.length, target, PORT));
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        List<Console> consoles = new ArrayList<>();
        Set<InetAddress> seen = new LinkedHashSet<>();
        byte[] buffer = new byte[MAX_REPLY_BYTES + 1];
        while (consoles.size() < MAX_CONSOLES && System.nanoTime() < deadline) {
            socket.setSoTimeout((int) Math.max(1,
                    TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
            DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(reply);
            } catch (SocketTimeoutException done) {
                break;
            }
            InetAddress sender = reply.getAddress();
            if (reply.getPort() != PORT || !sender.isSiteLocalAddress()
                    || (direct != null && !direct.equals(sender)) || seen.contains(sender)) {
                continue;
            }
            Console console = parseReply(reply);
            if (console != null) {
                seen.add(sender);
                consoles.add(console);
                if (direct != null) {
                    break;
                }
            }
        }
        return consoles;
    }

    static Console parseReply(DatagramPacket packet) {
        if (packet.getLength() > MAX_REPLY_BYTES) {
            return null;
        }
        String text = new String(packet.getData(), packet.getOffset(), packet.getLength(),
                StandardCharsets.UTF_8);
        String[] lines = text.split("\\r?\\n");
        if (lines.length == 0) {
            return null;
        }
        String[] status = lines[0].split(" ", 3);
        if (status.length < 2 || !status[0].equals("HTTP/1.1")
                || !(status[1].equals("200") || status[1].equals("620"))) {
            return null;
        }
        Map<String, String> fields = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int separator = lines[i].indexOf(':');
            if (separator < 0) {
                continue;
            }
            String name = lines[i].substring(0, separator).toLowerCase(Locale.ROOT);
            if (FIELDS.contains(name) && fields.putIfAbsent(name,
                    lines[i].substring(separator + 1).trim()) != null) {
                return null;
            }
        }
        String host = fields.getOrDefault("host-id", "");
        String firmware = fields.getOrDefault("system-version", "");
        if (!"PS5".equals(fields.get("host-type")) || !HOST_ID.matcher(host).matches()
                || !FIRMWARE.matcher(firmware).matches()) {
            return null;
        }
        String name = fields.getOrDefault("host-name", "PS5");
        if (name.isEmpty() || name.length() > 128 || name.indexOf('\uFFFD') >= 0
                || name.chars().anyMatch(Character::isISOControl)) {
            name = "PS5";
        }
        return new Console(packet.getAddress(), host, name, firmware, status[1].equals("620"));
    }
}
