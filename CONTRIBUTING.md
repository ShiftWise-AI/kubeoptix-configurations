# Como contribuir

Este repositório é um componente da plataforma KubeOptix.

## Branches

- Mantenha apenas `develop` e `main`.
- Inicie as alterações a partir de `develop`; `main` é a branch de produção/release.
- Descreva a alteração, o impacto e as validações ao propor um merge de `develop` para `main`.

## CI e releases

- Abra PRs locais `feature/*` ou `fix/*` para `develop`; para `main`, use `develop` ou `fix/*`.
- O check `check-flow` valida o repositório de origem e a rota do PR. O check `ci-required` exige Java 25/Maven, testes com PostgreSQL efêmero, actionlint e Trivy. PRs também constroem e escaneiam a imagem de validação com execução não-root. Em `main`, esse build redundante é pulado; as verificações da imagem efetiva de release continuam obrigatórias.
- Um merge válido em `main` inicia a release protegida no ambiente `quay-release`. O pipeline reserva uma versão SemVer de patch em um commit/tag separado, testa exatamente essa fonte e publica no Quay as referências de versão e `sha-<commit>`.
- `latest` e a atualização de `ConfigurationsImage` no Operator só avançam para a release mais recente cuja fonte ainda é a ponta de `main`. Os serviços compartilham o PR `feature/components` → `develop` do Operator, preservando pins e repetindo escritas concorrentes sem force-push. Após o merge em `develop`, promova as alterações do Operator para `main` por um PR manual separado. O pipeline não aprova nem mescla PRs e não implanta no OpenShift.
- Para recuperar uma execução, use `workflow_dispatch` em `main` com o SHA completo do merge original. Não apague nem mova tags de release.

Mescle primeiro o updater compartilhado no `develop` do Operator. Configure o ambiente `quay-release` restrito a `main`, sem aprovação adicional, e mantenha os secrets conforme [o runbook de CI/CD](docs/ci-cd.md). Em `develop` e `main`, `pedroarraes` revisa e faz o merge manual dos PRs, inclusive os próprios, após os checks e com a branch atualizada. Não há aprovação separada nem bypass. PRs antigos não são fechados automaticamente.

## Comandos

```bash
git fetch origin
git switch develop
git pull --ff-only origin develop
```