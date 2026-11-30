// Verifies an image's SBOM attestation with cosign and scans the attested SBOM
// with trivy. cosign verify-attestation checks the attestation's signature and
// prints the in-toto statement; trivy reads that statement directly (its
// "CycloneDX-type attestation" input), so the SBOM scanned is the one that was
// signed, not a copy from the build workspace.
//
// Takes the same key settings as cosignVerify: public_key (a path in this repo,
// read with readTrusted) or kms_key_arn.
def call(Map config = [:]) {
    def kms_key_arn = config.kms_key_arn
    def public_key = config.public_key
    if (!kms_key_arn && !public_key) {
        error('verifyAttestation: public_key or kms_key_arn is required')
    }
    def image = config.image ?: env.IMAGE_TAG ?: error('verifyAttestation: image is required')
    def predicate_type = config.predicate_type ?: 'cyclonedx'
    def severity = config.severity ?: 'CRITICAL,HIGH'
    def exit_code = config.containsKey('fail_on_vulnerability') && !config.fail_on_vulnerability ? '0' : '1'
    def ignore_unfixed = config.ignore_unfixed != null ? config.ignore_unfixed : true
    def db_repo = config.db_repository ?: 'artifactory.cloud.cms.gov/docker/aquasecurity/trivy-db'
    def output_name = config.output_name ?: 'attestation'
    def stagename = config.stage ?: 'Verify Attestation'
    def key_ref = public_key ? 'cosign-verify.pub' : "awskms:///${kms_key_arn}"
    def attestation = "${output_name}.cdx.intoto.jsonl"

    stage("${stagename}") {
        podTemplate(yaml: config.cosign_pod_yaml ?: readTrusted('resources/pods/cosign.yaml')) {
            node(POD_LABEL) {
                if (public_key) {
                    // From the trusted revision, as in cosignVerify.
                    writeFile file: key_ref, text: readTrusted(public_key)
                }
                container('cosign') {
                    registryAuth(config) {
                        // One verified statement per line. Re-attesting the same
                        // digest (a rebuild of an unchanged commit) adds lines
                        // that are each valid; keep the last.
                        sh """
                            cosign verify-attestation --key ${key_ref} \
                                --type ${predicate_type} \
                                --insecure-ignore-tlog=true \
                                ${image} > all-attestations.jsonl
                            tail -n 1 all-attestations.jsonl > ${attestation}
                            test -s ${attestation}
                        """
                    }
                }
                echo "Cosign attestation verified: ${image}"
                stash name: "${output_name}-attestation", includes: attestation
            }
        }
        podTemplate(yaml: config.trivy_pod_yaml ?: readTrusted('resources/pods/trivy.yaml')) {
            node(POD_LABEL) {
                unstash "${output_name}-attestation"
                try {
                    container('trivy') {
                        // The vulnerability DB is pulled through Artifactory.
                        registryAuth(config) {
                            sh """
                                trivy sbom ${attestation} \
                                    --db-repository ${db_repo} \
                                    --severity ${severity} \
                                    ${ignore_unfixed ? '--ignore-unfixed' : ''} \
                                    --exit-code 0 \
                                    --format table

                                trivy sbom ${attestation} \
                                    --db-repository ${db_repo} \
                                    --skip-db-update \
                                    --severity ${severity} \
                                    ${ignore_unfixed ? '--ignore-unfixed' : ''} \
                                    --exit-code ${exit_code} \
                                    --format json \
                                    --output ${output_name}-trivy.json
                            """
                        }
                    }
                } finally {
                    // Keep the report when the scan fails the build.
                    archiveArtifacts allowEmptyArchive: true, artifacts: "${output_name}-trivy.json, ${attestation}"
                }
            }
        }
    }
}
