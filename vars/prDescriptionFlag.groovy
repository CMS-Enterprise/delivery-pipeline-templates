// Reports whether the pull request a build belongs to has a flag line in its
// description: a line that is exactly the flag, such as `/update-image-tags`.
//
// A multibranch PR build reads PR CHANGE_ID. Otherwise the open PR whose head
// is `branch` is used. No PR, no flag line, or a failed lookup all return
// false, so a flag can only switch something on, never off by accident.
//
//   flag        the line to look for (required)
//   branch      head branch to look up when CHANGE_ID is not set
//   repo        owner/name (default CMS-Enterprise/delivery-pipeline-templates)
//   credential  usernamePassword credential whose password is a GitHub token
def call(Map config = [:]) {
    def flag = config.flag ?: error('prDescriptionFlag: flag is required')
    def repo = config.repo ?: 'CMS-Enterprise/delivery-pipeline-templates'
    def branch = config.branch ?: env.BRANCH_NAME
    def credential = config.credential ?: 'github-org-token'
    if (!(repo ==~ /[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+/)) {
        error("prDescriptionFlag: invalid repo '${repo}'")
    }

    def url
    if (env.CHANGE_ID) {
        if (!(env.CHANGE_ID ==~ /[0-9]+/)) {
            error("prDescriptionFlag: invalid CHANGE_ID '${env.CHANGE_ID}'")
        }
        url = "https://api.github.com/repos/${repo}/pulls/${env.CHANGE_ID}"
    } else if (branch) {
        def owner = repo.split('/')[0]
        def head = java.net.URLEncoder.encode("${owner}:${branch}", 'UTF-8')
        url = "https://api.github.com/repos/${repo}/pulls?state=open&head=${head}"
    } else {
        echo "prDescriptionFlag: no CHANGE_ID or branch; ${flag} not set"
        return false
    }

    def found = false
    try {
        def response = ''
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/curl.yaml')) {
            node(POD_LABEL) {
                container('curl') {
                    withCredentials([usernamePassword(credentialsId: credential,
                            usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) {
                        withEnv(["PR_URL=${url}"]) {
                            // Single-quoted: the token is expanded by the shell only.
                            response = sh(returnStdout: true, script: '''
                                set +x
                                curl -sSf --max-time 30 \
                                    -H "Authorization: Bearer $GH_TOKEN" \
                                    -H "Accept: application/vnd.github+json" \
                                    "$PR_URL"
                            ''')
                        }
                    }
                }
            }
        }
        // readJSON (pipeline-utility-steps) rather than a JSON class, which
        // the sandbox would need approving.
        def parsed = readJSON(text: response)
        def prs = parsed instanceof List ? parsed : [parsed]
        if (!prs) {
            echo "prDescriptionFlag: no open pull request for ${branch}; ${flag} not set"
            return false
        }
        def pr = prs[0]
        // An empty description is JSONNull, which Groovy does not treat as null.
        def body = pr.body instanceof String ? pr.body : ''
        def lines = body.readLines().collect { it.trim() }
        found = lines.contains(flag)
        echo "prDescriptionFlag: PR #${pr.number} ${found ? 'has' : 'does not have'} ${flag}"
    } catch (org.jenkinsci.plugins.workflow.steps.FlowInterruptedException err) {
        // An aborted build stays aborted.
        throw err
    } catch (Exception err) {
        echo "prDescriptionFlag: lookup failed (${err.message}); ${flag} not set"
        found = false
    }
    return found
}
