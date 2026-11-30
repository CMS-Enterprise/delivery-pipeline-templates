def call(Map config = [:]) {
    def test_args = config.test_args ?: '--coverage --ci'
    def working_dir = config.working_dir ?: '.'
    def myunstash = config.unstash ?: 'workspace'
    def stagename = config.stage ?: 'Jest Test'

    stage("${stagename}") {
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/node.yaml')) {
            node(POD_LABEL) {
                unstash "${myunstash}"
                def status = 0
                container('node') {
                    status = sh(returnStatus: true,
                        script: "cd ${working_dir} && npx jest ${test_args} --reporters=default --reporters=jest-junit")
                }
                junit allowEmptyResults: true, testResults: "${working_dir}/junit.xml"
                // archiveArtifacts, not publishHTML: the HTML Publisher plugin is
                // not installed on the controller, so publishHTML throws
                // NoSuchMethodError and fails the stage after the tests pass.
                archiveArtifacts allowEmptyArchive: true, artifacts: "${working_dir}/coverage/**"
                if (config.coverage_stash) {
                    // Handed to sonarqubeScan (sonar.javascript.lcov.reportPaths).
                    // Jest writes SF: paths relative to working_dir; SonarQube
                    // resolves relative paths from the repo root, so prefix them.
                    if (working_dir != '.') {
                        withEnv(["COV_PREFIX=${working_dir}/"]) {
                            sh '''
                                lcov="${COV_PREFIX}coverage/lcov.info"
                                [ -f "$lcov" ] || exit 0
                                awk -v p="$COV_PREFIX" \
                                    '/^SF:/ && substr($0, 4, 1) != "/" { $0 = "SF:" p substr($0, 4) } { print }' \
                                    "$lcov" > "$lcov.tmp" && mv "$lcov.tmp" "$lcov"
                            '''
                        }
                    }
                    stash name: config.coverage_stash, includes: "${working_dir}/coverage/lcov.info", allowEmpty: true
                }
                if (status != 0) {
                    error "Jest tests failed (exit ${status})"
                }
            }
        }
    }
}
