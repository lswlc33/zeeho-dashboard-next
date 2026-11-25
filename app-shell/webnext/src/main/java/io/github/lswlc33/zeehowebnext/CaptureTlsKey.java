package io.github.lswlc33.zeehowebnext;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.math.BigInteger;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Date;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.security.auth.x500.X500Principal;

/** 抓包仅在用户启动时生成本机自签名叶证书；不分发共用私钥，不安装系统 CA。 */
final class CaptureTlsKey {
    private static final String ALIAS = "capture_local_ec_tls_v1";
    private CaptureTlsKey() { }

    static synchronized SSLContext create() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            long now = System.currentTimeMillis();
            generator.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new java.security.spec.ECGenParameterSpec("secp256r1"))
                // TLS 在系统栈中先计算摘要；允许 Keystore 对该摘要完成 ECDSA 签名。
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                .setCertificateSubject(new X500Principal("CN=h5.zeehoev.com"))
                .setCertificateSerialNumber(new BigInteger(120, new SecureRandom()).add(BigInteger.ONE))
                .setCertificateNotBefore(new Date(now - 86_400_000L))
                .setCertificateNotAfter(new Date(now + 10L * 365 * 86_400_000L))
                .build());
            generator.generateKeyPair();
        }
        final PrivateKey key = (PrivateKey) store.getKey(ALIAS, null);
        final X509Certificate certificate = (X509Certificate) store.getCertificate(ALIAS);
        if (key == null || certificate == null) throw new IllegalStateException("capture_local_key_unavailable");
        // 只暴露抓包自己的别名，不能让 TLS 栈误选同一 Keystore 内的账号或感应钥匙。
        KeyManager manager = new X509ExtendedKeyManager() {
            private boolean ec(String type) { return type != null && type.startsWith("EC"); }
            @Override public String[] getServerAliases(String type, Principal[] issuers) { return ec(type) ? new String[]{ALIAS} : null; }
            @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) { return ec(type) ? ALIAS : null; }
            @Override public String chooseEngineServerAlias(String type, Principal[] issuers, SSLEngine engine) { return ec(type) ? ALIAS : null; }
            @Override public String[] getClientAliases(String type, Principal[] issuers) { return null; }
            @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) { return null; }
            @Override public X509Certificate[] getCertificateChain(String alias) { return ALIAS.equals(alias) ? new X509Certificate[]{certificate} : null; }
            @Override public PrivateKey getPrivateKey(String alias) { return ALIAS.equals(alias) ? key : null; }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(new KeyManager[]{manager}, null, new SecureRandom());
        return context;
    }
}
