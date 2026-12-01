// Verifies cosign signatures on one image (`image`) or several (`images`, all in
// one pod). Every image is checked and the failures are listed together.
//
// Two trust modes:
//
//   Key mode: public_key (a path in this repo) or kms_key_arn. For images this
//   pipeline signs itself.
//
//   Certificate mode: certificate_chain, a PEM file in this repo holding the CA
//   certificates that issue the signing certificate, parent of the leaf first
//   and the root last, e.g. ironbank-signing-certificate-chain.pem. The leaf is
//   the one carried in the signature; it must chain to this file and name the
//   expected identity. For vendors such as IronBank that sign with an X.509
//   certificate rather than a bare key, and rotate the leaf under the same CA.
//     certificate_identity / certificate_identity_regexp   the leaf's SAN
//     certificate_oidc_issuer / certificate_oidc_issuer_regexp
//         the leaf's OIDC issuer extension; default '^$' (none), which is what
//         a CA-issued, non-Fulcio certificate carries.
//   Certificates of this kind have no SCT and no Rekor entry, so both checks
//   are skipped, as the tlog check already is in key mode.
//
// With neither a key nor a chain, verification is skipped (callers such as
// trivyScan pass their whole config through).
//
// The key or chain is read with readTrusted, from the trusted revision, so a
// change under review cannot substitute its own.
def call(Map config = [:]) {
    def kms_key_arn = config.kms_key_arn
    def public_key = config.public_key
    def certificate_chain = config.certificate_chain
    if (certificate_chain && (kms_key_arn || public_key)) {
        error('cosignVerify: give either certificate_chain or a key (public_key / kms_key_arn), not both')
    }
    if (!kms_key_arn && !public_key && !certificate_chain) {
        echo 'No KMS key ARN, public key or certificate chain provided — skipping cosign verify'
        return
    }
    def images = config.images ?: [config.image ?: env.IMAGE_TAG ?: error('image or images is required (env.IMAGE_TAG is not set)')]
    images.each { image ->
        // Interpolated into the shell below.
        if (!(image ==~ /[A-Za-z0-9._\/:@-]+/)) {
            error("cosignVerify: invalid image reference '${image}'")
        }
    }
    def stagename = config.stage ?: 'Cosign Verify'

    def trust_file = certificate_chain ? 'cosign-verify-chain.pem' : 'cosign-verify.pub'
    def trust_flags
    if (certificate_chain) {
        trust_flags = "--certificate-chain ${trust_file} ${certificateFlags(config)} --insecure-ignore-sct=true"
    } else {
        trust_flags = "--key ${public_key ? trust_file : "awskms:///${kms_key_arn}"}"
    }

    stage("${stagename}") {
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/cosign.yaml')) {
            node(POD_LABEL) {
                if (certificate_chain || public_key) {
                    writeFile file: trust_file, text: readTrusted(certificate_chain ?: public_key)
                }
                container('cosign') {
                    registryAuth(config) {
                        sh """
                            failed=''
                            for image in ${images.join(' ')}; do
                                if cosign verify ${trust_flags} \
                                        --insecure-ignore-tlog=true \
                                        "\$image" > /dev/null; then
                                    echo "Cosign signature verified: \$image"
                                else
                                    failed="\$failed \$image"
                                fi
                            done
                            if [ -n "\$failed" ]; then
                                echo "Cosign signature verification FAILED for:"
                                for image in \$failed; do echo "  \$image"; done
                                exit 1
                            fi
                        """
                    }
                }
            }
        }
    }
}

// --certificate-identity* and --certificate-oidc-issuer* flags for certificate
// mode. Shared with verifyAttestation.
String certificateFlags(Map config) {
    def identity = config.certificate_identity
    def identity_regexp = config.certificate_identity_regexp
    if (!identity && !identity_regexp) {
        error('cosign certificate mode needs certificate_identity or certificate_identity_regexp')
    }
    def issuer = config.certificate_oidc_issuer
    def issuer_regexp = config.certificate_oidc_issuer_regexp ?: (issuer ? null : '^$')
    [identity, identity_regexp, issuer, issuer_regexp].findAll { it }.each { value ->
        // Single-quoted below; a quote would end the argument.
        if (value.contains("'")) {
            error("cosign certificate mode: value contains a quote: ${value}")
        }
    }
    def flags = identity ? "--certificate-identity '${identity}'" : "--certificate-identity-regexp '${identity_regexp}'"
    flags += issuer ? " --certificate-oidc-issuer '${issuer}'" : " --certificate-oidc-issuer-regexp '${issuer_regexp}'"
    return flags
}
