terraform {
  backend "remote" {
    hostname     = "artifactory.cloud.cms.gov"
    organization = "itopsplatf-terraform-state"
    workspaces {
      prefix = "demo-eks-"
    }
  }
}
