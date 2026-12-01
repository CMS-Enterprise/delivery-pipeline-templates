// Verifies the signed SBOM attestation of one image (`image`) or several
// (`images`), then scans each attested SBOM with trivy and with grype.
//
// cosign verify-attestation checks the attestation's signature; this step then
// keeps only a statement whose subject is the image's own digest, and scans
// that statement's predicate (the CycloneDX document). What is scanned is the
// SBOM that was signed, not a copy from the build workspace.
//
// Trust settings are cosignVerify's: public_key or kms_key_arn (key mode), or
// certificate_chain with certificate_identity[_regexp] and
// certificate_oidc_issuer[_regexp] (certificate mode, e.g. IronBank).
//
// An image given as an index (multi-arch) is resolved to its `platform`
// manifest (default linux/amd64) first: IronBank attaches attestations to the
// per-platform digests, not the index.
//
//   severity               trivy severities to report (CRITICAL,HIGH)
//   grype_fail_on          grype --fail-on level (high)
//   fail_on_vulnerability  false makes both scans report-only
//   ignore_unfixed         trivy --ignore-unfixed / grype --only-fixed (true)
//   output_name            file prefix; with several images each gets
//                          <output_name>-<image name>
//
// Outputs per image: <name>.cdx.intoto.jsonl (the verified statement),
// <name>.cdx.json (its SBOM), <name>-trivy.json and <name>-grype.json.
def call(Map config = [:]) {
    def kms_key_arn = config.kms_key_arn
    def public_key = config.public_key
    def certificate_chain = config.certificate_chain
    if (certificate_chain && (kms_key_arn || public_key)) {
        error('verifyAttestation: give either certificate_chain or a key (public_key / kms_key_arn), not both')
    }
    if (!kms_key_arn && !public_key && !certificate_chain) {
        error('verifyAttestation: public_key, kms_key_arn or certificate_chain is required')
    }
    def images = config.images ?: [config.image ?: env.IMAGE_TAG ?: error('verifyAttestation: image or images is required')]
    def predicate_type = config.predicate_type ?: 'cyclonedx'
    def platform = config.platform ?: 'linux/amd64'
    def severity = config.severity ?: 'CRITICAL,HIGH'
    def report_only = config.containsKey('fail_on_vulnerability') && !config.fail_on_vulnerability
    def grype_fail_on = config.grype_fail_on ?: 'high'
    def ignore_unfixed = config.ignore_unfixed != null ? config.ignore_unfixed : true
    def db_repo = config.db_repository ?: 'artifactory.cloud.cms.gov/docker/aquasecurity/trivy-db'
    def output_name = config.output_name ?: 'attestation'
    def stagename = config.stage ?: 'Verify Attestation'

    [predicate_type, platform, severity, grype_fail_on, db_repo, output_name].each { value ->
        if (!(value ==~ /[A-Za-z0-9._\/:,-]+/)) {
            error("verifyAttestation: invalid setting '${value}'")
        }
    }
    def platform_parts = platform.tokenize('/')
    if (platform_parts.size() != 2) {
        error("verifyAttestation: platform must be os/arch, got '${platform}'")
    }
    def platform_os = platform_parts[0]
    def platform_arch = platform_parts[1]
    // [image, name] pairs; names are file prefixes, unique per call.
    def targets = []
    def used = [] as Set
    images.each { image ->
        if (!(image ==~ /[A-Za-z0-9._\/:@-]+/)) {
            error("verifyAttestation: invalid image reference '${image}'")
        }
        def name = output_name
        if (images.size() > 1) {
            def base = image.replaceFirst(/@.*$/, '').replaceFirst(/:[^\/]*$/, '').tokenize('/').last()
            name = "${output_name}-${base}"
            def n = 2
            while (used.contains(name)) {
                name = "${output_name}-${base}-${n++}"
            }
        }
        used << name
        targets << [image, name]
    }
    def target_list = targets.collect { "${it[0]}=${it[1]}" }.join(' ')

    def trust_file = certificate_chain ? 'cosign-verify-chain.pem' : 'cosign-verify.pub'
    def trust_flags
    if (certificate_chain) {
        trust_flags = "--certificate-chain ${trust_file} ${cosignVerify.certificateFlags(config)} --insecure-ignore-sct=true"
    } else {
        trust_flags = "--key ${public_key ? trust_file : "awskms:///${kms_key_arn}"}"
    }
    def stash_name = "${output_name}-attestation"
    def archived = targets.collect { "${it[1]}.cdx.intoto.jsonl, ${it[1]}.cdx.json, ${it[1]}-trivy.json, ${it[1]}-grype.json" }.join(', ')

    stage("${stagename}") {
        podTemplate(yaml: config.cosign_pod_yaml ?: readTrusted('resources/pods/cosign.yaml')) {
            node(POD_LABEL) {
                if (certificate_chain || public_key) {
                    // From the trusted revision, as in cosignVerify.
                    writeFile file: trust_file, text: readTrusted(certificate_chain ?: public_key)
                }
                container('cosign') {
                    registryAuth(config) {
                        sh """
                            authfile="\$DOCKER_CONFIG/config.json"
                            failed=''
                            for target in ${target_list}; do
                                image="\${target%=*}"
                                name="\${target##*=}"
                                # Repository without tag or digest.
                                repo="\${image%@*}"
                                if [ "\$repo" = "\$image" ]; then
                                    last="\${image##*/}"
                                    case "\$last" in *:*) repo="\${image%:*}" ;; esac
                                fi

                                raw=\$(skopeo inspect --raw --authfile "\$authfile" "docker://\$image") || { failed="\$failed \$image"; continue; }
                                if echo "\$raw" | jq -e '.manifests' > /dev/null; then
                                    digest=\$(echo "\$raw" | jq -r --arg os ${platform_os} --arg arch ${platform_arch} \
                                        '[.manifests[] | select(.platform.os == \$os and .platform.architecture == \$arch) | .digest][0] // empty')
                                    if [ -z "\$digest" ]; then
                                        echo "verifyAttestation: \$image has no ${platform} manifest"
                                        failed="\$failed \$image"
                                        continue
                                    fi
                                else
                                    case "\$image" in
                                        *@sha256:*) digest="\${image#*@}" ;;
                                        *) digest=\$(skopeo inspect --authfile "\$authfile" --format '{{.Digest}}' "docker://\$image") ;;
                                    esac
                                fi

                                # One verified statement per line. Re-attesting the
                                # same digest (a rebuild of an unchanged commit) adds
                                # lines that are each valid; keep the last whose
                                # subject is this digest.
                                if cosign verify-attestation ${trust_flags} \
                                        --type ${predicate_type} \
                                        --insecure-ignore-tlog=true \
                                        "\$repo@\$digest" > "\$name.all.jsonl" &&
                                   jq -c --arg d "\${digest#sha256:}" \
                                        'select(.payload | @base64d | fromjson | [.subject[].digest.sha256] | index(\$d))' \
                                        "\$name.all.jsonl" | tail -n 1 > "\$name.cdx.intoto.jsonl" &&
                                   test -s "\$name.cdx.intoto.jsonl" &&
                                   jq '.payload | @base64d | fromjson | .predicate' \
                                        "\$name.cdx.intoto.jsonl" > "\$name.cdx.json" &&
                                   test -s "\$name.cdx.json"; then
                                    echo "Cosign attestation verified: \$image (\$digest)"
                                else
                                    echo "verifyAttestation: no verified ${predicate_type} attestation for \$image (\$digest)"
                                    failed="\$failed \$image"
                                fi
                                rm -f "\$name.all.jsonl"
                            done
                            if [ -n "\$failed" ]; then
                                echo "SBOM attestation verification FAILED for:"
                                for image in \$failed; do echo "  \$image"; done
                                exit 1
                            fi
                        """
                    }
                }
                stash name: stash_name, includes: '*.cdx.intoto.jsonl, *.cdx.json'
            }
        }

        def names = targets.collect { it[1] }.join(' ')
        // trivy then grype, one pod at a time (pod quota). Both always run, so a
        // trivy failure still leaves a grype report.
        def scan_error = null
        podTemplate(yaml: config.trivy_pod_yaml ?: readTrusted('resources/pods/trivy.yaml')) {
            node(POD_LABEL) {
                unstash stash_name
                try {
                    container('trivy') {
                        // The vulnerability DB is pulled through Artifactory.
                        registryAuth(config) {
                            // Every call is guarded, so one SBOM trivy cannot read
                            // (e.g. rpm and deb packages together) does not stop
                            // the others being scanned. Report-only, a non-zero
                            // exit can only be a tool error; it is listed in
                            // trivy-errors.txt and the build marked unstable.
                            sh """
                                failed=''
                                : > trivy-errors.txt
                                for name in ${names}; do
                                    echo "── trivy: \$name"
                                    if trivy sbom "\$name.cdx.json" \
                                            --db-repository ${db_repo} \
                                            --severity ${severity} \
                                            ${ignore_unfixed ? '--ignore-unfixed' : ''} \
                                            --exit-code ${report_only ? '0' : '1'} \
                                            --format json \
                                            --output "\$name-trivy.json"; then
                                        trivy convert --format table "\$name-trivy.json" || true
                                    elif [ -s "\$name-trivy.json" ]; then
                                        trivy convert --format table "\$name-trivy.json" || true
                                        failed="\$failed \$name"
                                    else
                                        echo "\$name" >> trivy-errors.txt
                                        failed="\$failed \$name"
                                    fi
                                done
                                if [ -n "\$failed" ] && [ "${report_only}" != "true" ]; then
                                    echo "trivy: ${severity} vulnerabilities or scan errors in:\$failed"
                                    exit 1
                                fi
                            """
                            def errors = readFile('trivy-errors.txt').trim()
                            if (errors) {
                                unstable("trivy could not scan the SBOM of: ${errors.tokenize('\n').join(', ')}")
                            }
                        }
                    }
                } catch (err) {
                    scan_error = err
                } finally {
                    archiveArtifacts allowEmptyArchive: true, artifacts: archived
                }
            }
        }
        podTemplate(yaml: config.grype_pod_yaml ?: readTrusted('resources/pods/grype.yaml')) {
            node(POD_LABEL) {
                unstash stash_name
                try {
                    container('grype') {
                        // As for trivy: report-only, a non-zero exit is a tool error.
                        sh """
                            failed=''
                            : > grype-errors.txt
                            for name in ${names}; do
                                echo "── grype: \$name"
                                if ! grype "sbom:\$name.cdx.json" \
                                        ${ignore_unfixed ? '--only-fixed' : ''} \
                                        -o table \
                                        -o "json=\$name-grype.json" \
                                        ${report_only ? '' : "--fail-on ${grype_fail_on}"}; then
                                    failed="\$failed \$name"
                                    [ -s "\$name-grype.json" ] || echo "\$name" >> grype-errors.txt
                                fi
                            done
                            if [ -n "\$failed" ] && [ "${report_only}" != "true" ]; then
                                echo "grype: vulnerabilities at or above ${grype_fail_on}, or scan errors, in:\$failed"
                                exit 1
                            fi
                        """
                        def errors = readFile('grype-errors.txt').trim()
                        if (errors) {
                            unstable("grype could not scan the SBOM of: ${errors.tokenize('\n').join(', ')}")
                        }
                    }
                } catch (err) {
                    scan_error = scan_error ?: err
                } finally {
                    archiveArtifacts allowEmptyArchive: true, artifacts: archived
                }
            }
        }
        if (scan_error) {
            throw scan_error
        }
    }
}
