package com.freereader.android.finder;

import com.freereader.android.core.util.Json;
import com.freereader.android.finder.ChatGptOAuth.Failure;
import com.freereader.android.finder.ChatGptOAuth.Grant;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static com.freereader.android.finder.ChatGptOAuth.required;

/** 只信任固定官方 JWKS 中的 RS256 公钥，不从令牌中取密钥或下载地址。 */
final class ChatGptOAuthOidc {
    private ChatGptOAuthOidc() {}

    static void verify(Grant g, String expectedSubject, String nonce, Map<?, ?> jwks) throws Failure {
        verify(g, expectedSubject, nonce, jwks, null);
    }

    static void verify(Grant g, String expectedSubject, String nonce, Map<?, ?> jwks, String previousId) throws Failure {
        try {
            String[] parts = g.idToken.split("\\.", -1);
            if (parts.length != 3) throw invalid();
            Map<?, ?> header = object(parts[0]);
            if (!"RS256".equals(header.get("alg")) || header.containsKey("crit") || header.containsKey("b64")) {
                throw invalid();
            }
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(publicKey(jwks, required(header, "kid")));
            signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(decode(parts[2]))) throw invalid();

            Map<?, ?> claims = object(parts[1]);
            Object aud = claims.get("aud");
            Object azp = claims.get("azp");
            if (aud instanceof List) {
                List<?> audiences = (List<?>) aud;
                if (!audiences.contains(g.clientId) || (audiences.size() > 1 && !g.clientId.equals(azp))) throw invalid();
            } else if (!g.clientId.equals(aud)) throw invalid();
            if (claims.containsKey("azp") && !g.clientId.equals(azp)) throw invalid();
            Object exp = claims.get("exp");
            if (!ChatGptOAuth.ISSUER.equals(claims.get("iss")) || !(exp instanceof Long)
                    || (long) exp <= System.currentTimeMillis() / 1000) throw invalid();
            // 刷新没有发起新的授权请求。若仍返回 nonce，只与本地上次验证过的令牌比对。
            if (nonce != null) {
                if (!nonce.equals(claims.get("nonce"))) throw invalid();
            } else if (claims.containsKey("nonce")) {
                String[] prior = previousId.split("\\.", -1);
                if (prior.length != 3 || !required(claims, "nonce").equals(object(prior[1]).get("nonce"))) throw invalid();
            }
            String subject = required(claims, "sub");
            if (!expectedSubject.isEmpty() && !expectedSubject.equals(subject)) {
                throw new Failure("登录身份与原账号不符，请重新选择账号");
            }
            g.subject = subject;
            if (claims.get("email") instanceof String) g.email = (String) claims.get("email");
        } catch (Failure e) {
            throw e;
        } catch (Exception | StackOverflowError e) {
            throw invalid();
        }
    }

    private static PublicKey publicKey(Map<?, ?> jwks, String kid) throws Exception {
        for (Object entry : (List<?>) jwks.get("keys")) {
            if (!(entry instanceof Map)) continue;
            Map<?, ?> k = (Map<?, ?>) entry;
            if (!kid.equals(k.get("kid")) || !"RSA".equals(k.get("kty"))) continue;
            if (k.containsKey("alg") && !"RS256".equals(k.get("alg"))) continue;
            if (k.containsKey("use") && !"sig".equals(k.get("use"))) continue;
            BigInteger n = new BigInteger(1, decode(required(k, "n")));
            BigInteger e = new BigInteger(1, decode(required(k, "e")));
            if (n.bitLength() < 2048) throw invalid();
            return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
        }
        throw invalid();
    }

    private static byte[] decode(String value) throws Failure {
        if (value.isEmpty() || value.indexOf('=') >= 0) throw invalid();
        return Base64.getUrlDecoder().decode(value);
    }

    private static Map<?, ?> object(String value) throws Failure {
        return (Map<?, ?>) Json.parse(new String(decode(value), StandardCharsets.UTF_8));
    }

    private static Failure invalid() { return new Failure("登录身份验证失败，请重新登录"); }
}
