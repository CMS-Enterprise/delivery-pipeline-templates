// Terraform runs from the pinned IronBank image in the pod, so no binary is
// downloaded at run time; the code's required_version constrains it. Providers
// fetched by `terraform init` must match the committed .terraform.lock.hcl and
// are ClamAV-scanned before plan. auto_approve: false stops after plan.
// provider_mirror (a network mirror URL, e.g. an Artifactory Terraform remote's
// .../api/terraform/<repo>/providers/) makes it the only provider source.
//
// Artifactory state, backend in the code: the code declares a `remote` backend
// on the Artifactory host (Artifactory serves Terraform's state.v2 API), and
// artifactory_credential names the usernamePassword credential whose password
// (an access token) is imported as TF_TOKEN_<host>, the variable Terraform
// reads for that host. A provider_mirror on the same host uses it too.
// workspace sets TF_WORKSPACE: with `workspaces { prefix = "p-" }`, workspace
// "dev" is state "p-dev".
//
// Artifactory state, backend generated: artifactory_state writes the backend
// block into terraform_dir at run time, for code that declares none:
//   [repo: '<backend repo key>', workspace: '<state name>',
//    host: 'artifactory.cloud.cms.gov', credential: 'jfrog-credentials']
// It imports the token the same way.
void call(Map config = [:], String environment) {
    def tf_dir = config.terraform_dir ?: "terraform/environments/${environment}"
    def var_file = config.var_files?."${environment}" ?: "${environment}.tfvars"
    def backend_config = config.backend_config?."${environment}" ?: ''
    def auto_approve = config.auto_approve != null ? config.auto_approve : false
    def token_credential = config.token_credential ?: ''
    def provider_mirror = config.provider_mirror ?: ''
    if (provider_mirror && !provider_mirror.endsWith('/')) {
        provider_mirror = "${provider_mirror}/"
    }
    def state = config.artifactory_state ?: [:]
    def state_host = state.host ?: config.artifactory_host ?: 'artifactory.cloud.cms.gov'
    def workspace = config.workspace ?: ''
    if (workspace && !(workspace ==~ /[A-Za-z0-9._-]+/)) {
        error("terraformDeploy: invalid workspace '${workspace}'")
    }
    if (state) {
        if (!state.repo || !state.workspace) {
            error('terraformDeploy: artifactory_state needs repo and workspace')
        }
        [state_host, state.repo, state.workspace].each { value ->
            if (!(value ==~ /[A-Za-z0-9._-]+/)) {
                error("terraformDeploy: invalid artifactory_state value '${value}'")
            }
        }
    }
    // The Artifactory token is imported when a credential is named, for the
    // generated backend, or for a mirror on that host. Not config.credential:
    // callers merge awsConfig, whose credential is the AWS one.
    def needs_token = config.artifactory_credential || state || provider_mirror.startsWith("https://${state_host}/")
    def artifactory_credential = needs_token ? (state.credential ?: config.artifactory_credential ?: 'jfrog-credentials') : ''
    // Terraform's credential variable for a host: dots become underscores and
    // dashes double underscores.
    def host_token_var = "TF_TOKEN_${state_host.replace('-', '__').replace('.', '_')}".toString()
    def myunstash = config.unstash ?: ''
    def stagename = config.stage ?: "Terraform Deploy (${environment})"

    stage("${stagename}") {
        podTemplate(yaml: config.pod_yaml ?: readTrusted('resources/pods/terraform.yaml')) {
            node(POD_LABEL) {
                if (myunstash) {
                    unstash "${myunstash}"
                } else {
                    checkout scm
                }
                def cli_env = []
                if (provider_mirror) {
                    def cli_config = "${env.WORKSPACE}/.terraform-cli.tfrc"
                    writeFile file: cli_config, text: """provider_installation {
  network_mirror {
    url = "${provider_mirror}"
  }
}
"""
                    cli_env = ["TF_CLI_CONFIG_FILE=${cli_config}"]
                }
                if (workspace) {
                    cli_env += ["TF_WORKSPACE=${workspace}"]
                }
                if (state) {
                    // Generated, not committed: the backend's repo key differs
                    // per environment and project.
                    writeFile file: "${tf_dir}/zz_artifactory_backend.tf", text: """terraform {
  backend "remote" {
    hostname     = "${state_host}"
    organization = "${state.repo}"
    workspaces {
      name = "${state.workspace}"
    }
  }
}
"""
                    echo "Terraform state: ${state_host}, repository ${state.repo}, workspace ${state.workspace}"
                }
                // Applies the mirror config, the Artifactory token for the state
                // backend, and the Terraform Cloud/Enterprise token for code that
                // uses app.terraform.io backends or modules.
                def withTerraformEnv = { Closure body ->
                    def creds = []
                    if (artifactory_credential) {
                        creds << usernamePassword(credentialsId: artifactory_credential,
                                                  usernameVariable: 'TF_ARTIFACTORY_USER', passwordVariable: host_token_var)
                    }
                    if (token_credential) {
                        creds << string(credentialsId: token_credential, variable: 'TF_TOKEN_app_terraform_io')
                    }
                    withEnv(cli_env) {
                        withCredentials(creds) {
                            body()
                        }
                    }
                }
                dir(tf_dir) {
                    container('terraform') {
                        withTerraformEnv {
                            sh """
                                terraform version
                                terraform init -input=false -lockfile=readonly -no-color \
                                    ${backend_config ? "-backend-config=${backend_config}" : ''}
                            """
                        }
                    }
                    container('clamav') {
                        sh """
                            freshclam
                            clamscan --infected --recursive .terraform/providers
                        """
                    }
                    container('terraform') {
                        withTerraformEnv {
                            sh "terraform plan -input=false -var-file=${var_file} -no-color -out=tfplan"
                            if (auto_approve) {
                                sh 'terraform apply -input=false -no-color tfplan'
                            }
                        }
                    }
                    archiveArtifacts allowEmptyArchive: true, artifacts: 'tfplan'
                }
            }
        }
    }
}
