package com.meidinanyang.heater;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/** Account-authorized Meiju provisioning. Requests go only to the Meiju gateway. */
final class MeijuClient {
    private static final String ENDPOINT = "https://mp-prod.smartmidea.net/mas/v5/app/proxy?alias=";
    private static final String APP_ID = "900";
    private static final String APP_KEY = "46579c15";
    private static final String LOGIN_PARAMETER = "ad0ee21d48a64bf49f4fb583ab76e799";
    private static final String SIGN_PREFIX = "prod_secret123@muc";
    private static final String SIGN_PARAMETER = "PROD_VnoClJI9aikS8dyy";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT);
    private final String clientId;
    private String accessToken;

    MeijuClient(String account) throws Exception {
        clientId = hash("SHA-256", "Hello, " + account + "!").substring(0, 16);
    }

    List<DeviceStore.Profile> fetch(String account, String password, HeaterClient.Device device)
            throws Exception {
        JSONObject loginId = request("/v1/user/login/id/get", general().put("loginAccount", account));
        if (loginId == null || loginId.optString("loginId").isEmpty()) {
            throw new IOException("美居未识别该账号");
        }
        String time = stamp();
        JSONObject iot = new JSONObject().put("clientType", 1).put("deviceId", clientId)
                .put("iampwd", hash("MD5", hash("MD5", password)))
                .put("iotAppId", APP_ID).put("loginAccount", account)
                .put("password", hash("SHA-256", loginId.getString("loginId")
                        + hash("SHA-256", password) + LOGIN_PARAMETER))
                .put("reqId", requestId()).put("stamp", time);
        JSONObject client = new JSONObject().put("appKey", APP_KEY).put("deviceId", clientId)
                .put("platform", 2);
        JSONObject login = request("/mj/user/login", new JSONObject().put("iotData", iot)
                .put("data", client).put("timestamp", time).put("stamp", time));
        if (login == null) {
            throw new IOException("美居登录未成功");
        }
        accessToken = login.getJSONObject("mdata").getString("accessToken");

        JSONObject homeResponse = request("/v1/homegroup/list/get", new JSONObject());
        JSONArray homes = homeResponse == null ? new JSONArray() : homeResponse.getJSONArray("homeList");
        List<DeviceStore.Profile> profiles = new ArrayList<>();
        for (int home = 0; home < homes.length(); home++) {
            String homeId = homes.getJSONObject(home).getString("homegroupId");
            for (boolean littleEndian : new boolean[] {false, true}) {
                String udp = udpId(device.id, littleEndian);
                JSONObject reply = request("/v2/iot/secure/getToken", general().put("udpid", udp)
                        .put("homegroupId", homeId)
                        .put("applianceCodes", new JSONArray().put(Long.toString(device.id))));
                JSONArray keys = reply == null ? null : reply.optJSONArray("tokenlist");
                if (keys == null) continue;
                for (int i = 0; i < keys.length(); i++) {
                    JSONObject key = keys.getJSONObject(i);
                    if (udp.equalsIgnoreCase(key.optString("udpId"))) {
                        profiles.add(new DeviceStore.Profile(device.address.getHostAddress(),
                                key.getString("token"), key.getString("key")));
                    }
                }
            }
            if (!profiles.isEmpty()) return profiles;
        }
        throw new IOException("美居未返回凭据，请确认热水器已绑定到此账号");
    }

    private JSONObject general() throws Exception {
        return new JSONObject().put("src", APP_ID).put("format", "2").put("stamp", stamp())
                .put("platformId", "1").put("deviceId", clientId).put("reqId", requestId())
                .put("uid", JSONObject.NULL).put("clientType", "1").put("appId", APP_ID)
                .put("language", "en_US");
    }

    private JSONObject request(String path, JSONObject body) throws Exception {
        if (!body.has("reqId")) body.put("reqId", requestId());
        if (!body.has("stamp")) body.put("stamp", stamp());
        String json = body.toString().replace("\\/", "/");
        String timestamp = Long.toString(System.currentTimeMillis() / 1000);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(bytes(SIGN_PARAMETER), "HmacSHA256"));
        String signature = hex(mac.doFinal(bytes(SIGN_PREFIX + json + timestamp)));

        HttpsURLConnection http = (HttpsURLConnection) new URL(ENDPOINT + path).openConnection();
        http.setInstanceFollowRedirects(false);
        http.setConnectTimeout(10000);
        http.setReadTimeout(10000);
        http.setRequestMethod("POST");
        http.setRequestProperty("content-type", "application/json; charset=utf-8");
        http.setRequestProperty("secretVersion", "1");
        http.setRequestProperty("sign", signature);
        http.setRequestProperty("random", timestamp);
        if (accessToken != null) http.setRequestProperty("accessToken", accessToken);
        http.setDoOutput(true);
        try {
            try (OutputStream output = http.getOutputStream()) {
                output.write(bytes(json));
            }
            if (http.getResponseCode() != 200) {
                throw new IOException("美居服务暂时不可用（HTTP " + http.getResponseCode() + "）");
            }
            try (InputStream input = http.getInputStream()) {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] chunk = new byte[2048];
                int count;
                while ((count = input.read(chunk)) != -1) {
                    if (response.size() + count > 1024 * 1024) throw new IOException("美居应答过大");
                    response.write(chunk, 0, count);
                }
                JSONObject envelope = new JSONObject(new String(response.toByteArray(), StandardCharsets.UTF_8));
                int code = envelope.optInt("code", -1);
                if (code != 0) {
                    if (path.equals("/v2/iot/secure/getToken")) return null;
                    throw new IOException("美居请求未成功（代码 " + code + "）");
                }
                return envelope.optJSONObject("data");
            }
        } finally {
            http.disconnect();
        }
    }

    private static String udpId(long id, boolean littleEndian) throws Exception {
        byte[] encoded = new byte[6];
        for (int i = 0; i < encoded.length; i++) {
            encoded[littleEndian ? i : 5 - i] = (byte) (id >> (8 * i));
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded);
        byte[] folded = new byte[16];
        for (int i = 0; i < folded.length; i++) folded[i] = (byte) (digest[i] ^ digest[i + 16]);
        return hex(folded);
    }

    private static String requestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String stamp() {
        return STAMP.format(ZonedDateTime.now(ZoneOffset.UTC));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String hash(String algorithm, String value) throws Exception {
        return hex(MessageDigest.getInstance(algorithm).digest(bytes(value)));
    }

    private static String hex(byte[] data) {
        StringBuilder value = new StringBuilder(data.length * 2);
        for (byte part : data) {
            value.append(Character.forDigit(part >> 4 & 15, 16));
            value.append(Character.forDigit(part & 15, 16));
        }
        return value.toString();
    }
}
