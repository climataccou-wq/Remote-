package com.devicecontrolhub.app;

import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.appcompat.app.AppCompatActivity;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends AppCompatActivity {
    WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    // Результат (валидный JSON) возвращается в JS: window.onNative(id, json)
    void cb(String id, String json) {
        runOnUiThread(() -> web.evaluateJavascript("onNative(" + JSONObject.quote(id) + "," + json + ")", null));
    }

    static byte[] hex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    class Bridge {
        int seq = 0;

        // Поиск в локальной сети: SSDP (ТВ и др.) + miIO hello (Xiaomi/Roborock)
        @JavascriptInterface
        public void ssdp(String id) {
            new Thread(() -> {
                JSONArray out = new JSONArray();
                Set<String> seen = new HashSet<>();
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setBroadcast(true);
                    s.setSoTimeout(1500);
                    byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: ssdp:all\r\n\r\n").getBytes();
                    s.send(new DatagramPacket(q, q.length, InetAddress.getByName("239.255.255.250"), 1900));
                    byte[] hello = new byte[32];
                    Arrays.fill(hello, (byte) 0xFF);
                    hello[0] = 0x21; hello[1] = 0x31; hello[2] = 0; hello[3] = 0x20;
                    s.send(new DatagramPacket(hello, 32, InetAddress.getByName("255.255.255.255"), 54321));
                    long end = System.currentTimeMillis() + 3500;
                    while (System.currentTimeMillis() < end) {
                        DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
                        s.receive(p); // таймаут -> исключение -> выход из цикла
                        String ip = p.getAddress().getHostAddress();
                        boolean miio = p.getLength() == 32 && p.getData()[0] == 0x21;
                        String info = miio ? "MIIO" : new String(p.getData(), 0, p.getLength());
                        if (seen.add(ip + miio)) out.put(new JSONObject().put("ip", ip).put("info", info));
                    }
                } catch (Exception ignored) { }
                cb(id, out.toString());
            }).start();
        }

        // Команда пылесосу по протоколу miIO (UDP 54321, AES-128-CBC, токен из Mi Home)
        @JavascriptInterface
        public void miio(String id, String ip, String tokenHex, String method, String params) {
            new Thread(() -> {
                String res;
                try (DatagramSocket s = new DatagramSocket()) {
                    s.setSoTimeout(3000);
                    InetAddress a = InetAddress.getByName(ip);
                    byte[] token = hex(tokenHex);
                    byte[] hello = new byte[32];
                    Arrays.fill(hello, (byte) 0xFF);
                    hello[0] = 0x21; hello[1] = 0x31; hello[2] = 0; hello[3] = 0x20;
                    s.send(new DatagramPacket(hello, 32, a, 54321));
                    DatagramPacket r = new DatagramPacket(new byte[4096], 4096);
                    s.receive(r);
                    ByteBuffer rb = ByteBuffer.wrap(r.getData(), 0, 32);
                    int did = rb.getInt(8), stamp = rb.getInt(12);

                    MessageDigest md = MessageDigest.getInstance("MD5");
                    byte[] key = md.digest(token);
                    md.update(key);
                    byte[] iv = md.digest(token);
                    Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
                    int n = ++seq;
                    byte[] body = c.doFinal(("{\"id\":" + n + ",\"method\":\"" + method + "\",\"params\":" + params + "}").getBytes());

                    ByteBuffer pk = ByteBuffer.allocate(32 + body.length);
                    pk.putShort((short) 0x2131).putShort((short) (32 + body.length)).putInt(0).putInt(did).putInt(stamp + 1);
                    pk.put(token).put(body);
                    byte[] sum = MessageDigest.getInstance("MD5").digest(pk.array());
                    System.arraycopy(sum, 0, pk.array(), 16, 16);
                    s.send(new DatagramPacket(pk.array(), pk.capacity(), a, 54321));

                    s.receive(r);
                    int len = r.getLength();
                    if (len > 32) {
                        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
                        res = new String(c.doFinal(r.getData(), 32, len - 32)).trim();
                    } else res = "{\"error\":\"пустой ответ\"}";
                } catch (Exception e) {
                    res = "{\"error\":" + JSONObject.quote(String.valueOf(e)) + "}";
                }
                cb(id, res);
            }).start();
        }
    }
}
