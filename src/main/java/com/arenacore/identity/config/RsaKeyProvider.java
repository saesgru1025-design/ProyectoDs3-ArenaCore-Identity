package com.arenacore.identity.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

@Component
public class RsaKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(RsaKeyProvider.class);
    private static final String PEM_BEGIN = "-----BEGIN PRIVATE KEY-----";
    private static final String PEM_END = "-----END PRIVATE KEY-----";

    private final RSAKey rsaKey;

    /** Constructor para pruebas unitarias: genera una clave efimera en memoria. */
    public RsaKeyProvider() {
        this("", "", "");
    }

    @Autowired
    public RsaKeyProvider(
            @Value("${arenacore.jwt.private-key-path:}") String privateKeyPath,
            @Value("${arenacore.jwt.private-key:}") String privateKeyPem,
            @Value("${arenacore.jwt.key-id:}") String configuredKeyId) {
        try {
            if (privateKeyPem != null && !privateKeyPem.isBlank()) {
                this.rsaKey = fromPrivateKey(parsePrivateKey(privateKeyPem), configuredKeyId);
            } else if (privateKeyPath != null && !privateKeyPath.isBlank()) {
                this.rsaKey = loadOrCreate(Path.of(privateKeyPath), configuredKeyId);
            } else {
                this.rsaKey = generateKey(configuredKeyId);
                log.warn("ARENACORE_JWT_PRIVATE_KEY_PATH no configurado: se usara una clave RSA efimera en memoria");
            }
        } catch (Exception e) {
            throw new IllegalStateException("No se pudo inicializar el par de llaves RSA para RS256", e);
        }
    }

    public RSAKey getRsaKey() {
        return rsaKey;
    }

    public RSAPublicKey getPublicKey() {
        try {
            return rsaKey.toRSAPublicKey();
        } catch (JOSEException e) {
            throw new IllegalStateException("Error obteniendo la llave publica RSA", e);
        }
    }

    public JWKSet getPublicJwkSet() {
        return new JWKSet(rsaKey.toPublicJWK());
    }

    private RSAKey loadOrCreate(Path keyPath, String configuredKeyId) throws Exception {
        if (Files.exists(keyPath)) {
            RSAKey loaded = fromPrivateKey(parsePrivateKey(Files.readString(keyPath, StandardCharsets.UTF_8)), configuredKeyId);
            log.info("Clave RSA de Identity cargada desde {}", keyPath);
            return loaded;
        }
        RSAKey generated = generateKey(configuredKeyId);
        persistPrivateKey(keyPath, generated);
        log.info("Clave RSA de Identity generada y persistida en {}", keyPath);
        return generated;
    }

    private RSAKey generateKey(String configuredKeyId) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        return buildRsaKey((RSAPrivateKey) keyPair.getPrivate(), (RSAPublicKey) keyPair.getPublic(), configuredKeyId);
    }

    private RSAKey fromPrivateKey(RSAPrivateKey privateKey, String configuredKeyId) throws Exception {
        if (!(privateKey instanceof RSAPrivateCrtKey crtKey)) {
            throw new IllegalArgumentException("La clave privada RSA debe estar en formato PKCS#8 con componentes CRT");
        }
        RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(crtKey.getModulus(), crtKey.getPublicExponent()));
        return buildRsaKey(privateKey, publicKey, configuredKeyId);
    }

    private RSAKey buildRsaKey(RSAPrivateKey privateKey, RSAPublicKey publicKey, String configuredKeyId) throws Exception {
        return new RSAKey.Builder(publicKey)
                .privateKey(privateKey)
                .keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256)
                .keyID(resolveKeyId(publicKey, configuredKeyId))
                .build();
    }

    private String resolveKeyId(RSAPublicKey publicKey, String configuredKeyId) throws Exception {
        if (configuredKeyId != null && !configuredKeyId.isBlank()) {
            return configuredKeyId.trim();
        }
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(publicKey.getEncoded());
        String thumbprint = Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, 22);
        return "arenacore-" + thumbprint;
    }

    private RSAPrivateKey parsePrivateKey(String pem) throws Exception {
        if (pem == null || pem.isBlank()) {
            throw new IllegalArgumentException("PEM de clave privada vacio");
        }
        String normalized = pem.replace("\\n", "\n").trim();
        String base64 = normalized
                .replace(PEM_BEGIN, "")
                .replace(PEM_END, "")
                .replaceAll("\\s", "");
        byte[] der = Base64.getDecoder().decode(base64);
        return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private void persistPrivateKey(Path keyPath, RSAKey key) throws Exception {
        Path absolute = keyPath.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String pem = PEM_BEGIN + "\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(key.toRSAPrivateKey().getEncoded())
                + "\n" + PEM_END + "\n";
        Files.writeString(absolute, pem, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            Files.setPosixFilePermissions(absolute, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Sistemas de archivos sin POSIX: se conserva la escritura por defecto.
        }
    }
}
