// Runs the per-service image tests against promoted images, in parallel: verify
// the signature, verify and scan the SBOM attestation, then smoke, Playwright and
// JMeter tests with the image running as a native sidecar on localhost.
//
// Shared by demos/Jenkinsfile and demos/Jenkinsfile.cd, so the CD-only pipeline
// tests exactly what the full pipeline does.
//
//   images        [service: image reference]
//   app_targets   [service: [port:, health:, uid:]]
//   cosign        cosignVerify / verifyAttestation settings (public_key, ...)
//   registry, credential, image_pull_secret
//   e2e_dir       Playwright project (default demos/e2e)
//   demos_dir     where <service>/tests/jmeter/test-plan.jmx live (default demos)
def call(Map config = [:]) {
    def images = config.images ?: error('imageTests: images is required')
    def app_targets = config.app_targets ?: error('imageTests: app_targets is required')
    def cosign = config.cosign ?: [:]
    def registry = config.registry ?: 'artifactory.cloud.cms.gov'
    def credential = config.credential ?: 'jfrog-credentials'
    def e2e_dir = config.e2e_dir ?: 'demos/e2e'
    def demos_dir = config.demos_dir ?: 'demos'
    def per_service_minutes = config.timeout_minutes ?: 20
    def registry_auth = [registry: registry, credential: credential]

    def pull_secret = imagePullSecret(
        name: config.image_pull_secret ?: 'jfrog-pull',
        registry: registry,
        credential: credential,
        stage: 'Image Tests: pull secret'
    )
    // A list rather than the map itself: CPS handles single-argument closures
    // over lists, the pattern the Jenkinsfiles already use.
    def branches = (images.keySet() as List).collectEntries { name ->
        def image = images[name]
        def target = app_targets[name] ?: error("imageTests: no app target for ${name}")
        def local_url = "http://localhost:${target.port}"
        def withApp = { String pod_file ->
            appSidecarPod([
                image: image,
                port: target.port,
                run_as_user: target.uid,
                probe_path: target.health,
                image_pull_secret: pull_secret
            ], readTrusted(pod_file))
        }
        // A sidecar that cannot be pulled leaves its pod Pending forever; the
        // plugin's pull-backoff check does not cover init containers, so bound
        // each service's tests.
        ["Image Tests: ${name}": { timeout(time: per_service_minutes, unit: 'MINUTES') {
            // Verify the signature and the SBOM attestation before consuming
            // the image.
            cosignVerify(cosign + registry_auth + [
                image: image,
                stage: "Cosign Verify: ${name}"
            ])
            verifyAttestation(cosign + registry_auth + [
                image: image,
                output_name: "attestation-${name}",
                stage: "Verify Attestation: ${name}"
            ])
            smokeTest(
                url: "${local_url}${target.health}",
                retries: 3,
                retry_delay_seconds: 5,
                pod_yaml: withApp('resources/pods/curl.yaml'),
                stage: "Smoke: ${name}"
            )
            playwrightTest(
                base_url: local_url,
                selenium_url: '',
                working_dir: e2e_dir,
                workers: 2,
                output_name: "playwright-${name}",
                pod_yaml: withApp('resources/pods/playwright.yaml'),
                stage: "Playwright: ${name}"
            )
            jmeterTest(
                test_plan: "${demos_dir}/${name}/tests/jmeter/test-plan.jmx",
                properties: [HOST: 'localhost', PORT: target.port],
                output_name: "jmeter-${name}",
                pod_yaml: withApp('resources/pods/jmeter.yaml'),
                stage: "JMeter: ${name}"
            )
        } }]
    }
    branches.failFast = false
    parallel branches
}
