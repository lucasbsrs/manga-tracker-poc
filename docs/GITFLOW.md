# Pull requests automáticos com Gitflow

Cada push para uma branch de trabalho executa o workflow. O primeiro push com commits a integrar abre um PR por destino. Novos commits atualizam os PRs abertos da mesma branch.

| Branch de origem | Destino |
| --- | --- |
| `feature/*`, `bugfix/*` | `develop` |
| `release/*`, `hotfix/*` | Branch padrão do repositório (hoje `master`) e `develop` |

Crie `develop` a partir de `master` uma vez no remoto, se ela ainda não existir. Crie features, correções comuns e releases a partir de `develop`. Crie hotfixes a partir da branch de produção. Mantenha a branch de release ou hotfix até integrar os dois PRs.

No GitHub, habilite **Settings → Actions → General → Workflow permissions → Allow GitHub Actions to create and approve pull requests**. O workflow usa `GITHUB_TOKEN` para abrir os PRs. Revisão e merge seguem as regras do repositório. [Configuração do GitHub Actions](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/enabling-features-for-your-repository/managing-github-actions-settings-for-a-repository#preventing-github-actions-from-creating-or-approving-pull-requests)

[Workflow](../.github/workflows/gitflow-pr.yml)
