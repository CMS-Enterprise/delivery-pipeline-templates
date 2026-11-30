def call(Map config = [:]) {
    def project_key = config.project_key ?: env.REPO_NAME
    def sonar_url = config.url ?: 'https://sonarqube.cloud.cms.gov'
    def source_path = config.source_path ?: '.'
    // Globs for test files under source_path, e.g. '**/*_test.go,**/*.spec.ts'.
    // They are analysed as tests and left out of the sources, so test code
    // does not count as uncovered new code in the coverage gate.
    def test_inclusions = config.test_inclusions ?: ''
    if (test_inclusions && !(test_inclusions ==~ /[A-Za-z0-9_.\/,*-]+/)) {
        error("sonarqubeScan: unsafe test_inclusions ${test_inclusions}")
    }
    def exclusions = [config.exclusions ?: '', test_inclusions].findAll { it }.join(',')
    def quality_gate_wait = config.quality_gate_wait != false
    // MB for the JS/TS analyzer's Node.js heap. Left unset it scales to ~55% of
    // the container limit, which with the scanner JVM overruns it (OOMKilled).
    def node_maxspace = config.node_maxspace ?: 2048
    // Coverage reports from the Test stage: stash names to unstash over the
    // workspace, and analysis properties naming the reports, e.g.
    // sonar_properties: ['sonar.go.coverage.reportPaths': 'demos/go/coverage.out'].
    def coverage_stashes = config.coverage_stashes ?: []
    // Not "properties": that name is the Jenkins job-properties step.
    def sonar_properties = config.sonar_properties ?: [:]
    def property_flags = (sonar_properties.keySet() as List).collect { key ->
        def value = "${sonar_properties[key]}"
        if (!(key ==~ /sonar\.[A-Za-z0-9._-]+/) || !(value ==~ /[A-Za-z0-9_.\/,*-]+/)) {
            error("sonarqubeScan: unsafe property ${key}=${value}")
        }
        "'-D${key}=${value}'"
    }.join(' ')

    stage("SonarQube Analysis") {
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/sonar-scanner.yaml')) {
            node(POD_LABEL) {
                unstash "workspace"
                coverage_stashes.each { name -> unstash name }
                container('sonar-scanner') {
                    withCredentials([string(credentialsId: config.token_credential ?: 'sonarqube-token', variable: 'SONAR_TOKEN')]) {
                        sh """
                            sonar-scanner \
                                -Dsonar.host.url=${sonar_url} \
                                -Dsonar.token=\$SONAR_TOKEN \
                                -Dsonar.projectKey=${project_key} \
                                -Dsonar.sources=${source_path} \
                                ${exclusions ? "'-Dsonar.exclusions=${exclusions}'" : ''} \
                                ${test_inclusions ? "-Dsonar.tests=${source_path} '-Dsonar.test.inclusions=${test_inclusions}'" : ''} \
                                -Dsonar.javascript.node.maxspace=${node_maxspace} \
                                ${property_flags} \
                                -Dsonar.qualitygate.wait=${quality_gate_wait}
                        """
                    }
                }
            }
        }
    }
}
