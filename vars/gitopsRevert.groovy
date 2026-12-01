// Rolls a gitops change back by reverting its commit in the manifest repository
// and pushing the revert, so the rollback is itself a reviewed-in-git change
// that the cluster's gitops controller applies. `commit` is the SHA that
// gitopsPromote returned. Returns the SHA of the revert commit.
def call(Map config = [:], String environment) {
    def manifest_repo = config.manifest_repo ?: error('gitopsRevert: manifest_repo is required')
    def manifest_host_path = manifest_repo.replaceFirst('^https?://', '')
    def manifest_branch = config.manifest_branch ?: 'main'
    def commit = config.commit ?: error('gitopsRevert: commit is required')
    if (!(commit ==~ /[0-9a-f]{7,40}/)) {
        error("gitopsRevert: invalid commit '${commit}'")
    }
    def revert = null

    stage(config.stage ?: "GitOps Rollback (${environment})") {
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/kustomize.yaml')) {
            node(POD_LABEL) {
                container('git') {
                    withCredentials([usernamePassword(credentialsId: config.git_credential ?: 'github-org-token', usernameVariable: 'GIT_USER', passwordVariable: 'GIT_PASS')]) {
                        sh """
                            git clone --branch ${manifest_branch} https://\${GIT_USER}:\${GIT_PASS}@${manifest_host_path} manifests
                            cd manifests
                            git config user.email "jenkins@ci.internal"
                            git config user.name "Jenkins Pipeline"
                            git revert --no-edit ${commit}
                            git push origin ${manifest_branch}
                        """
                        revert = sh(script: 'git -C manifests rev-parse HEAD', returnStdout: true).trim()
                        echo "GitOps: reverted ${commit} in ${manifest_branch} with ${revert}"
                    }
                }
            }
        }
    }
    return revert
}
