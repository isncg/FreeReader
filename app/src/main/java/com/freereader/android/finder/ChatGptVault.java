package com.freereader.android.finder;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import com.freereader.android.core.util.Json;
import com.freereader.android.core.util.JsonOut;
import com.freereader.android.finder.ChatGptOAuth.Grant;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** 订阅身份和所有令牌放在一个不参与备份的密文文件中，轮换时整体替换。 */
final class ChatGptVault implements ChatGptSession.Store {
    private static final String ALIAS = "freereader.chatgpt.v1";
    private static final String PROVIDER = "AndroidKeyStore";
    private final AtomicFile profile;
    private final AtomicFile installation;
    private final File registrations;

    ChatGptVault(Context context) {
        File dir = context.getNoBackupFilesDir();
        profile = new AtomicFile(new File(dir, "chatgpt.gcm"));
        installation = new AtomicFile(new File(dir, "chatgpt.host"));
        registrations = new File(dir, "chatgpt-clients");
    }

    synchronized String hostId() throws IOException {
        if (installation.getBaseFile().isFile()) {
            return new String(installation.readFully(), StandardCharsets.UTF_8);
        }
        String id = "urn:uuid:" + UUID.randomUUID();
        write(installation, id.getBytes(StandardCharsets.UTF_8));
        return id;
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance(PROVIDER);
        ks.load(null);
        SecretKey existing = (SecretKey) ks.getKey(ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new GeneralSecurityException("登录密钥不可用");
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return gen.generateKey();
    }

    static byte[] seal(Grant g, SecretKey key) throws GeneralSecurityException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("client", g.clientId);
        m.put("subject", g.subject);
        m.put("email", g.email);
        m.put("id", g.idToken);
        m.put("access", g.accessToken);
        m.put("refresh", g.refreshToken);
        m.put("scope", g.scope);
        m.put("expires", g.expiresAt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new GeneralSecurityException("GCM IV");
        byte[] data = cipher.doFinal(JsonOut.write(m).getBytes(StandardCharsets.UTF_8));
        byte[] result = new byte[iv.length + data.length];
        System.arraycopy(iv, 0, result, 0, iv.length);
        System.arraycopy(data, 0, result, iv.length, data.length);
        return result;
    }

    static Grant unseal(byte[] data, SecretKey key) throws GeneralSecurityException {
        if (data.length < 28) throw new GeneralSecurityException("登录信息不完整");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
        Object m = Json.parse(new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8));
        Grant g = new Grant();
        g.clientId = Json.firstString(m, "client");
        g.subject = Json.firstString(m, "subject");
        g.email = Json.firstString(m, "email");
        g.idToken = Json.firstString(m, "id");
        g.accessToken = Json.firstString(m, "access");
        g.refreshToken = Json.firstString(m, "refresh");
        g.scope = Json.firstString(m, "scope");
        g.expiresAt = Long.parseLong(Json.firstString(m, "expires"));
        return g;
    }

    private static void write(AtomicFile file, byte[] value) throws IOException {
        FileOutputStream out = file.startWrite();
        try {
            out.write(value);
            file.finishWrite(out);
        } catch (IOException | RuntimeException e) {
            file.failWrite(out);
            throw e;
        }
    }

    public boolean exists() {
        File file = profile.getBaseFile();
        return file.isFile() || new File(file.getPath() + ".bak").isFile();
    }

    public Grant load() throws Exception {
        return unseal(profile.readFully(), key(false));
    }

    static String registrationId(Grant g) {
        return UUID.nameUUIDFromBytes(g.clientId.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** 退出后仅记住已验证的客户端与账号对应关系，重新登录仍需浏览器授权。 */
    void remember(Grant g) throws Exception {
        if (!registrations.isDirectory() && !registrations.mkdirs()) throw new IOException("无法保存注册信息");
        AtomicFile file = new AtomicFile(new File(registrations, registrationId(g)));
        if (file.getBaseFile().exists()) {
            Grant saved = unseal(file.readFully(), key(false));
            if (!saved.clientId.equals(g.clientId) || !saved.subject.equals(g.subject)) {
                throw new GeneralSecurityException("注册身份不符");
            }
        }
        write(file, seal(ChatGptSession.registration(g), key(true)));
    }

    List<Grant> remembered() {
        List<Grant> result = new ArrayList<>();
        File[] files = registrations.listFiles();
        if (files != null) for (File file : files) {
            if (!file.isFile() || file.getName().contains(".")) continue;
            try {
                Grant g = unseal(new AtomicFile(file).readFully(), key(false));
                result.add(ChatGptSession.registration(g));
            } catch (Exception ignored) { /* 不可解密的记录不能用于重新授权 */ }
        }
        return result;
    }

    void forget() throws Exception {
        if (exists()) throw new IOException("请先退出登录");
        File[] files = registrations.listFiles();
        if (files != null) for (File file : files) new AtomicFile(file).delete();
        String[] remaining = registrations.list();
        if (remaining == null ? registrations.exists() : remaining.length > 0) {
            throw new IOException("无法清除本机注册信息");
        }
        clear();
    }

    public void save(Grant g) throws Exception {
        byte[] bytes = seal(g, key(true));
        write(profile, bytes);
        if (!java.util.Arrays.equals(bytes, profile.readFully())) throw new IOException("保存登录状态失败");
    }

    public void clear() throws Exception {
        profile.delete();
        if (exists()) throw new IOException("无法删除本机登录信息");
        String[] saved = registrations.list();
        if (saved != null && saved.length > 0) return;
        KeyStore ks = KeyStore.getInstance(PROVIDER);
        ks.load(null);
        ks.deleteEntry(ALIAS);
    }
}
