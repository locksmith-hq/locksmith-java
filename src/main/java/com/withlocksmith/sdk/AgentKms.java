package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Uses KMS keys the agent has a grant on, without ever holding one. Get it from {@link
 * LocksmithAgent#kms()}. A key is named by its id, such as {@code kms_orders}. Everything is plain
 * bytes. An encryption context is optional and not secret, and has to be given again to decrypt.
 */
public final class AgentKms {
    private final Function<Call, byte[]> gateway;

    AgentKms(Function<Call, byte[]> gateway) {
        this.gateway = gateway;
    }

    /** Encrypts a plaintext. */
    public KmsCiphertext encrypt(String keyId, byte[] plaintext) {
        return encrypt(keyId, plaintext, null);
    }

    /** Encrypts a plaintext under a context. */
    public KmsCiphertext encrypt(String keyId, byte[] plaintext, byte @Nullable [] context) {
        Fields in = new Fields();
        in.plaintext = plaintext;
        in.context = context;
        return ciphertext(post(keyId, "encrypt", in));
    }

    /** Decrypts a ciphertext made without a context. */
    public KmsPlaintext decrypt(String keyId, byte[] ciphertext) {
        return decrypt(keyId, ciphertext, null);
    }

    /** Decrypts a ciphertext with the context it was made under. */
    public KmsPlaintext decrypt(String keyId, byte[] ciphertext, byte @Nullable [] context) {
        Fields in = new Fields();
        in.ciphertext = ciphertext;
        in.context = context;
        Fields out = post(keyId, "decrypt", in);
        return new KmsPlaintext(need(out.plaintext), out.keyVersion);
    }

    /** Encrypts a ciphertext again with the key's newest version, without a context. */
    public KmsCiphertext reEncrypt(String keyId, byte[] ciphertext) {
        return reEncrypt(keyId, ciphertext, null, null);
    }

    /**
     * Encrypts a ciphertext again with the key's newest version. The agent does not see the
     * plaintext.
     *
     * @param context the context it was made under
     * @param newContext the context from now on; null keeps the old one
     */
    public KmsCiphertext reEncrypt(
            String keyId,
            byte[] ciphertext,
            byte @Nullable [] context,
            byte @Nullable [] newContext) {
        Fields in = new Fields();
        in.ciphertext = ciphertext;
        in.context = context;
        in.newContext = newContext;
        return ciphertext(post(keyId, "re_encrypt", in));
    }

    /** Makes a data key. */
    public KmsDataKey generateDataKey(String keyId) {
        return generateDataKey(keyId, null);
    }

    /** Makes a data key, encrypted under a context. */
    public KmsDataKey generateDataKey(String keyId, byte @Nullable [] context) {
        Fields in = new Fields();
        in.context = context;
        Fields out = post(keyId, "generate_data_key", in);
        return new KmsDataKey(need(out.plaintext), need(out.ciphertext), out.keyVersion);
    }

    /** Signs a message. */
    public KmsSignature sign(String keyId, byte[] message) {
        Fields in = new Fields();
        in.message = message;
        Fields out = post(keyId, "sign", in);
        return new KmsSignature(need(out.signature), out.keyVersion);
    }

    /** Whether this is the key's signature of the message. A wrong one gives false. */
    public boolean verify(String keyId, byte[] message, byte[] signature) {
        Fields in = new Fields();
        in.message = message;
        in.signature = signature;
        return need(post(keyId, "verify", in).valid);
    }

    /** Makes a MAC of a message. */
    public KmsMac generateMac(String keyId, byte[] message) {
        Fields in = new Fields();
        in.message = message;
        Fields out = post(keyId, "generate_mac", in);
        return new KmsMac(need(out.mac), out.keyVersion);
    }

    /** Whether this is the key's MAC of the message. A wrong one gives false. */
    public boolean verifyMac(String keyId, byte[] message, byte[] mac) {
        Fields in = new Fields();
        in.message = message;
        in.mac = mac;
        return need(post(keyId, "verify_mac", in).valid);
    }

    private static KmsCiphertext ciphertext(Fields out) {
        return new KmsCiphertext(need(out.ciphertext), out.keyVersion, out.sourceKeyVersion);
    }

    private static <T> T need(@Nullable T field) {
        if (field == null) {
            throw Json.unexpected(LocksmithAgent.GATEWAY);
        }
        return field;
    }

    private Fields post(String keyId, String operation, Fields in) {
        String path = "/v1/kms/keys/" + Call.segment(keyId) + "/" + operation;
        byte[] answer = gateway.apply(new Call("POST", path).json(in));
        return Json.read(LocksmithAgent.GATEWAY, answer, new TypeReference<>() {});
    }

    /** Every field of every operation, in and out. Jackson does the base64. */
    private static final class Fields {
        @JsonProperty byte @Nullable [] plaintext;
        @JsonProperty byte @Nullable [] ciphertext;
        @JsonProperty byte @Nullable [] context;

        @JsonProperty("new_context")
        byte @Nullable [] newContext;

        @JsonProperty byte @Nullable [] message;
        @JsonProperty byte @Nullable [] signature;
        @JsonProperty byte @Nullable [] mac;
        @JsonProperty @Nullable Boolean valid;

        @JsonProperty("key_version")
        @Nullable Integer keyVersion;

        @JsonProperty("source_key_version")
        @Nullable Integer sourceKeyVersion;
    }
}
