// Sets image tags in the gitops manifest repository's environment overlay and
// pushes the change; the cluster's gitops controller (Flux, Argo CD) applies it.
// Returns the SHA of the commit pushed, or null when the overlay already held
// these images and nothing was committed. Pass that SHA to gitopsRevert to roll
// the change back.
def call(Map config = [:], String environment) {
    def manifest_repo = config.manifest_repo ?: error("manifest_repo is required")
    def manifest_host_path = manifest_repo.replaceFirst('^https?://', '')
    def manifest_branch = config.manifest_branch ?: 'main'
    def image_tag = env.IMAGE_TAG ?: env.GIT_SHORT_HASH
    def environment_path = config.environment_path ?: environment
    def target_service = config.target_service ?: env.REPO_NAME
    def image_overrides = config.image_overrides ?: [:]
    def commit = null

    stage(config.stage ?: "GitOps Promote (${environment})") {
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/kustomize.yaml')) {
            node(POD_LABEL) {
                container('git') {
                    withCredentials([usernamePassword(credentialsId: config.git_credential ?: 'github-org-token', usernameVariable: 'GIT_USER', passwordVariable: 'GIT_PASS')]) {
                        sh """
                            git clone --branch ${manifest_branch} https://\${GIT_USER}:\${GIT_PASS}@${manifest_host_path} manifests
                        """
                    }
                }
                container('kustomize') {
                    dir("manifests/${environment_path}") {
                        if (image_overrides) {
                            image_overrides.each { name, image ->
                                sh "kustomize edit set image ${name}=${image}"
                            }
                        } else {
                            sh "kustomize edit set image ${target_service}=${image_tag}"
                        }
                    }
                }
                container('git') {
                    withCredentials([usernamePassword(credentialsId: config.git_credential ?: 'github-org-token', usernameVariable: 'GIT_USER', passwordVariable: 'GIT_PASS')]) {
                        dir('manifests') {
                            def changed = sh(script: 'git status --porcelain', returnStdout: true).trim()
                            if (!changed) {
                                echo "GitOps: ${environment_path} already has these images; nothing to commit"
                                return
                            }
                            sh """
                                git config user.email "jenkins@ci.internal"
                                git config user.name "Jenkins Pipeline"
                                git add .
                                git commit -m "deploy to ${environment}: build ${env.BUILD_NUMBER}"
                                git push origin ${manifest_branch}
                            """
                            commit = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
                            echo "GitOps: pushed ${commit} to ${manifest_branch}"
                        }
                    }
                }
            }
        }
    }
    return commit
}
