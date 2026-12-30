# demo-apps

Six small apps of two teams in one repository, one per language of the platform's templates. Each shows another
setup of [charts/app](https://github.com/bnidp/platform/blob/main/charts/app/README.md).

One repository per app is what the platform recommends. This one is shared to have one place to look at. What
teams can do to each other in a shared repository is in the
[contracts](https://github.com/bnidp/platform/blob/main/docs/contracts.md#shared-repositories).

| App | Language | Team | What its `deploy/values.yaml` shows |
|---|---|---|---|
| [storefront](apps/storefront) | TypeScript | shop | `calls` to two apps, autoscaling |
| [catalog](apps/catalog) | Go | shop | a ConfigMap mounted as a file, `calledBy` |
| [orders](apps/orders) | Java, not written yet | shop | PostgreSQL with its address as a file, a migration before each release, a call to the other team |
| [shipping](apps/shipping) | .NET, not written yet | delivery | a secret from OpenBao as a file, `calledBy` an app of the other team |
| [rates](apps/rates) | Python, not written yet | delivery | one host on the internet |
| [notifier](apps/notifier) | Rust | delivery | a worker without HTTP, a sidecar, a call to the other team |

```
storefront --> catalog
storefront --> orders --> shipping
notifier ----> orders
rates -------> api.frankfurter.dev
```

The apps are built against LearnKube's
[40-item Kubernetes production readiness checklist](https://learnkube.com/production-best-practices);
[production-readiness.md](https://github.com/bnidp/platform/blob/main/docs/production-readiness.md) says where each
item stands, also those that are not met.

## Work on an app

Each folder is what a repository of its own would be: its tools, tasks, `Containerfile` and `deploy/`.

```sh
cd apps/catalog
mise install
mise run dev
mise run test
mise run lint
mise run conformance   # the image, run as the platform runs it; needs docker
```

`mise install && lefthook install` at the root gives what the apps share, `mise run lint:workflows`.

## Delivery

| | |
|---|---|
| Pull request | `ci.yaml` checks the apps that it changes. The team in [CODEOWNERS](.github/CODEOWNERS) approves |
| Preview | the label `preview-<app>` deploys that app to `https://<app>-pr-<n>.lab.localhost`; several labels, several apps |
| Release | release-please opens a pull request per app. Merging it makes the tag `<app>-v<version>`, the image and the deployment to staging, of that app only |

Commits follow [Conventional Commits](https://www.conventionalcommits.org/). Keep a commit to one app: each app
gets the commits that touch its folder, and so its version.

An app that is made from a template leaves behind what is there once for all: `.github`, `lefthook.yml` and the two
files of release-please. A new one also needs a line in `CODEOWNERS`, in `release-please-config.json` and in
`.release-please-manifest.json`, and its entry in the
[catalog](https://github.com/bnidp/platform/blob/main/docs/onboarding.md).

The ruleset in `.github/rulesets` is applied by hand:
`gh api --method POST repos/bnidp/demo-apps/rulesets --input .github/rulesets/main.json`. Without it `CODEOWNERS` is
only a hint.
