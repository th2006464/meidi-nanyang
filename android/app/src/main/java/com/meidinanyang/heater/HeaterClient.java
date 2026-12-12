package com.meidinanyang.heater;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Calendar;
import java.util.TimeZone;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** LAN protocol for model 5110170G, E3 subtype 166, transport v3. */
final class HeaterClient {
    static final int MIN = 35;
    static final int MAX = 65;
    private static final int IO_TIMEOUT_MS = 3500;
    private static final int E3 = 0xe3;
    private static final int QUERY = 3;
    private static final int SET = 2;
    private static final int APPLIANCE = 0xa0;
    private static final SecureRandom RANDOM = new SecureRandom();
    // Fixed protocol parameters published by midea-local. Device credentials are separate.
    private static final byte[] LEGACY_AES = hex("6a92ef406bad2f0359baad994171ea6d");
    private static final byte[] PACKET_SALT =
            "xhdiwjnchekd4d512chdjx5d8e4c394D2D7S".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DISCOVERY = hex(
            "5a5a0111480092000000000000000000000000000000000000000000000000000000000000000000"
            + "7f75bd6b3e4f8b762e849c6e578d6590036e9d4342a50f1f569eb8ec918e92e5");

    static final class Status {
        final int current;
        final int target;
        final boolean heating;

        Status(int current, int target, boolean heating) {
            this.current = current;
            this.target = target;
            this.heating = heating;
        }
    }

    static final class Device {
        final InetAddress address;
        final int port;
        final long id;

        Device(InetAddress address, int port, long id) {
            this.address = address;
            this.port = port;
            this.id = id;
        }
    }

    static InetAddress localAddress(String ip) throws IOException {
        if (!ip.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) {
            throw new IOException("请输入热水器的局域网 IPv4 地址");
        }
        InetAddress address = InetAddress.getByName(ip);
        if (!(address instanceof Inet4Address)
                || !(address.isSiteLocalAddress() || address.isLinkLocalAddress())) {
            throw new IOException("请输入热水器的局域网 IPv4 地址");
        }
        return address;
    }

    static Status communicate(String ip, String token, String key, Integer target)
            throws IOException, GeneralSecurityException {
        if (target != null && (target < MIN || target > MAX)) {
            throw new IOException("目标温度需在 35–65 °C 内");
        }
        Device device = discover(localAddress(ip));
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(device.address, device.port), IO_TIMEOUT_MS);
            socket.setSoTimeout(IO_TIMEOUT_MS);
            Session session = new Session(socket, device.id);
            session.authenticate(hex(token), hex(key));
            session.readApplianceVersion();

            Status status = session.query();
            if (target == null || status.target == target) {
                return status;
            }
            byte[] body = new byte[20];
            body[0] = 0x14;
            body[1] = 0x08;
            body[2] = target.byteValue();
            session.sendMessage(SET, body);
            Status confirmed = session.query();
            if (confirmed.target != target) {
                throw new IOException("设备回报 " + confirmed.target + " °C，调温未确认");
            }
            return confirmed;
        }
    }

    static Device discover(InetAddress address) throws IOException, GeneralSecurityException {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(IO_TIMEOUT_MS);
            for (int port : new int[] {6445, 20086}) {
                socket.send(new DatagramPacket(DISCOVERY, DISCOVERY.length, address, port));
            }
            long deadline = System.nanoTime() + IO_TIMEOUT_MS * 1_000_000L;
            while (System.nanoTime() < deadline) {
                DatagramPacket datagram = new DatagramPacket(new byte[512], 512);
                socket.setSoTimeout(remainingMs(deadline));
                try {
                    socket.receive(datagram);
                } catch (SocketTimeoutException error) {
                    break;
                }
                if (address.equals(datagram.getAddress()) || address.getHostAddress().equals("255.255.255.255")) {
                    byte[] response = Arrays.copyOf(datagram.getData(), datagram.getLength());
                    try {
                        return decodeDiscovery(datagram.getAddress(), response);
                    } catch (IOException | GeneralSecurityException error) {
                        if (address.equals(datagram.getAddress())) {
                            throw error;
                        }
                    }
                }
            }
        }
        throw new IOException("未发现热水器，请检查设备 IP 和 Wi-Fi");
    }

    private static Device decodeDiscovery(InetAddress address, byte[] response)
            throws IOException, GeneralSecurityException {
        if (response.length < 104 || u8(response[0]) != 0x83 || response[1] != 0x70
                || response[8] != 0x5a || response[9] != 0x5a) {
            throw new IOException("设备未返回受支持的 v3 发现应答");
        }
        byte[] data = Arrays.copyOfRange(response, 8, response.length - 16);
        byte[] info = aes("AES/ECB/PKCS5Padding", Cipher.DECRYPT_MODE, LEGACY_AES,
                Arrays.copyOfRange(data, 40, data.length - 16));
        if (info.length < 41) {
            throw new IOException("设备发现应答不完整");
        }
        int nameLength = u8(info[40]);
        int subtypeOffset = 57 + nameLength;
        if (info.length < subtypeOffset + 2) {
            throw new IOException("设备未返回完整型号信息");
        }
        String name = new String(info, 41, nameLength, StandardCharsets.US_ASCII);
        String model = new String(info, 17, 8, StandardCharsets.US_ASCII);
        int subtype = u8(info[subtypeOffset]) | u8(info[subtypeOffset + 1]) << 8;
        if (!name.startsWith("midea_e3_") || !"5110170G".equals(model) || subtype != 166) {
            throw new IOException("此版本仅支持美的 E3 5110170G（子类型 166）");
        }
        int port = ByteBuffer.wrap(info, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        long id = 0;
        for (int i = 0; i < 6; i++) {
            id |= (long) u8(data[20 + i]) << (8 * i);
        }
        if (port < 1 || port > 65535 || id == 0) {
            throw new IOException("设备发现应答无效");
        }
        return new Device(address, port, id);
    }

    private static final class Session {
        final Socket socket;
        final DataInputStream input;
        final OutputStream output;
        final long id;
        byte[] transportKey;
        int sequence;
        int protocol;

        Session(Socket socket, long id) throws IOException {
            this.socket = socket;
            this.input = new DataInputStream(socket.getInputStream());
            this.output = socket.getOutputStream();
            this.id = id;
        }

        void authenticate(byte[] token, byte[] key) throws IOException, GeneralSecurityException {
            if (token.length != 64 || key.length != 32) {
                throw new IOException("设备 Token 或 Key 格式有误");
            }
            writeFrame(0, token);
            byte[] response = readFrame(1, deadline());
            if (response.length != 64) {
                throw new IOException("设备鉴权失败，请检查 Token 和 Key");
            }
            byte[] plain = aes("AES/CBC/NoPadding", Cipher.DECRYPT_MODE, key,
                    Arrays.copyOf(response, 32));
            if (!MessageDigest.isEqual(digest("SHA-256", plain),
                    Arrays.copyOfRange(response, 32, 64))) {
                throw new IOException("设备鉴权失败，请检查 Token 和 Key");
            }
            transportKey = new byte[32];
            for (int i = 0; i < 32; i++) {
                transportKey[i] = (byte) (plain[i] ^ key[i]);
            }
            sequence = 0;
        }

        void readApplianceVersion() throws IOException, GeneralSecurityException {
            sendMessage(APPLIANCE, new byte[19]);
            try {
                protocol = u8(readMessage(APPLIANCE, -1)[8]);
            } catch (SocketTimeoutException ignored) {
                // The verified E3 device accepts version 0 when the optional probe is unanswered.
            }
        }

        Status query() throws IOException, GeneralSecurityException {
            sendMessage(QUERY, new byte[] {1, 1});
            byte[] reply = readMessage(QUERY, 1);
            if (reply.length < 18) {
                throw new IOException("热水器未返回完整的温度状态");
            }
            return new Status(u8(reply[15]), u8(reply[16]), (reply[12] & 2) != 0);
        }

        void sendMessage(int type, byte[] body) throws IOException, GeneralSecurityException {
            writeFrame(6, packet(id, message(protocol, type, body)));
        }

        byte[] readMessage(int type, int body) throws IOException, GeneralSecurityException {
            long limit = deadline();
            while (true) {
                byte[] packet = readFrame(3, limit);
                if (packet.length < 72 || packet[0] != 0x5a || packet[1] != 0x5a
                        || (packet.length - 56) % 16 != 0) {
                    continue;
                }
                int packetType = u8(packet[3]) << 8 | u8(packet[2]);
                if (packetType == 0x1001 || packetType == 0x0001) {
                    continue;
                }
                byte[] reply = aes("AES/ECB/PKCS5Padding", Cipher.DECRYPT_MODE, LEGACY_AES,
                        Arrays.copyOfRange(packet, 40, packet.length - 16));
                if (reply.length >= 12 && u8(reply[0]) == 0xaa && u8(reply[2]) == E3
                        && u8(reply[9]) == type && (body < 0 || u8(reply[10]) == body)) {
                    return reply;
                }
            }
        }

        void writeFrame(int type, byte[] payload) throws IOException, GeneralSecurityException {
            boolean encrypted = type == 6;
            int padding = encrypted ? (16 - (payload.length + 2) % 16) % 16 : 0;
            int size = payload.length + padding + (encrypted ? 32 : 0);
            byte[] header = {(byte) 0x83, 0x70, (byte) (size >> 8), (byte) size,
                    0x20, (byte) ((padding << 4) | type)};
            byte[] plain = new byte[2 + payload.length + padding];
            plain[0] = (byte) (sequence >> 8);
            plain[1] = (byte) sequence;
            sequence = (sequence + 1) % 4095;
            System.arraycopy(payload, 0, plain, 2, payload.length);
            if (padding != 0) {
                byte[] random = new byte[padding];
                RANDOM.nextBytes(random);
                System.arraycopy(random, 0, plain, 2 + payload.length, padding);
            }
            if (encrypted) {
                byte[] ciphertext = aes("AES/CBC/NoPadding", Cipher.ENCRYPT_MODE, transportKey, plain);
                output.write(concat(header, ciphertext, digest("SHA-256", header, plain)));
            } else {
                output.write(concat(header, plain));
            }
            output.flush();
        }

        byte[] readFrame(int expectedType, long limit) throws IOException, GeneralSecurityException {
            byte[] header = new byte[6];
            socket.setSoTimeout(remainingMs(limit));
            input.readFully(header);
            int size = (u8(header[2]) << 8) | u8(header[3]);
            if (u8(header[0]) != 0x83 || header[1] != 0x70 || header[4] != 0x20
                    || (header[5] & 15) != expectedType || size > 4096) {
                throw new IOException("设备返回异常数据帧");
            }
            byte[] payload = new byte[size + 2];
            socket.setSoTimeout(remainingMs(limit));
            input.readFully(payload);
            if (expectedType == 1) {
                return Arrays.copyOfRange(payload, 2, payload.length);
            }

            int encryptedLength = payload.length - 32;
            int padding = u8(header[5]) >> 4;
            if (encryptedLength < 16 || encryptedLength % 16 != 0
                    || encryptedLength < padding + 2) {
                throw new IOException("设备返回的加密数据帧长度无效");
            }
            byte[] plain = aes("AES/CBC/NoPadding", Cipher.DECRYPT_MODE, transportKey,
                    Arrays.copyOf(payload, encryptedLength));
            if (!MessageDigest.isEqual(digest("SHA-256", header, plain),
                    Arrays.copyOfRange(payload, encryptedLength, payload.length))) {
                throw new IOException("设备应答校验失败");
            }
            return Arrays.copyOfRange(plain, 2, plain.length - padding);
        }
    }

    static byte[] message(int version, int type, byte[] body) {
        byte[] message = new byte[11 + body.length];
        message[0] = (byte) 0xaa;
        message[1] = (byte) (message.length - 1);
        message[2] = (byte) E3;
        message[8] = (byte) version;
        message[9] = (byte) type;
        System.arraycopy(body, 0, message, 10, body.length);
        int checksum = 0;
        for (int i = 1; i < message.length - 1; i++) {
            checksum += u8(message[i]);
        }
        message[message.length - 1] = (byte) -checksum;
        return message;
    }

    private static byte[] packet(long id, byte[] message) throws GeneralSecurityException {
        byte[] encrypted = aes("AES/ECB/PKCS5Padding", Cipher.ENCRYPT_MODE, LEGACY_AES, message);
        ByteBuffer fixed = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        fixed.put(new byte[] {0x5a, 0x5a, 1, 0x11});
        fixed.putShort((short) (56 + encrypted.length));
        fixed.put((byte) 0x20);
        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        fixed.position(12);
        fixed.put((byte) (now.get(Calendar.MILLISECOND) / 10));
        fixed.put((byte) now.get(Calendar.SECOND));
        fixed.put((byte) now.get(Calendar.MINUTE));
        fixed.put((byte) now.get(Calendar.HOUR_OF_DAY));
        fixed.put((byte) now.get(Calendar.DAY_OF_MONTH));
        fixed.put((byte) (1 + now.get(Calendar.MONTH)));
        fixed.put((byte) (now.get(Calendar.YEAR) % 100));
        fixed.put((byte) (now.get(Calendar.YEAR) / 100));
        fixed.putLong(id);
        byte[] unsigned = concat(fixed.array(), encrypted);
        return concat(unsigned, digest("MD5", unsigned, PACKET_SALT));
    }

    static byte[] hex(String source) {
        if ((source.length() & 1) != 0 || !source.matches("[0-9a-fA-F]*")) {
            throw new IllegalArgumentException("凭据必须是十六进制字符");
        }
        byte[] result = new byte[source.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) Integer.parseInt(source.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    private static int u8(byte value) {
        return value & 0xff;
    }

    private static long deadline() {
        return System.nanoTime() + IO_TIMEOUT_MS * 1_000_000L;
    }

    private static int remainingMs(long deadline) throws SocketTimeoutException {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
            throw new SocketTimeoutException();
        }
        return (int) Math.max(1, left / 1_000_000L);
    }

    private static byte[] aes(String mode, int operation, byte[] key, byte[] data)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(mode);
        SecretKeySpec secret = new SecretKeySpec(key, "AES");
        if (mode.contains("CBC")) {
            cipher.init(operation, secret, new IvParameterSpec(new byte[16]));
        } else {
            cipher.init(operation, secret);
        }
        return cipher.doFinal(data);
    }

    private static byte[] digest(String algorithm, byte[]... parts)
            throws GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance(algorithm);
        for (byte[] part : parts) {
            digest.update(part);
        }
        return digest.digest();
    }

    private static byte[] concat(byte[]... parts) {
        int size = 0;
        for (byte[] part : parts) {
            size += part.length;
        }
        ByteBuffer result = ByteBuffer.allocate(size);
        for (byte[] part : parts) {
            result.put(part);
        }
        return result.array();
    }
}
