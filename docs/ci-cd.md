# CI/CD: kubeoptix-configurations

O workflow [.github/workflows/ci-release.yml](../.github/workflows/ci-release.yml) valida PRs, testa Java 25 com PostgreSQL efêmero, escaneia fontes e imagem, publica no Quay e contribui para um PR compartilhado de pins no Operator. Não implanta diretamente no OpenShift.

## Fluxo

1. Abra um PR local `feature/*` ou `fix/*` para `develop`; promova `develop` para `main` por outro PR. `fix/*` também pode ir direto a `main`.
2. PRs exigem `check-flow` e `ci-required`, com branch atualizada. O CI executa actionlint, testes da automação, Maven com PostgreSQL, Trivy e build/scan da imagem de validação com execução não-root.
3. O merge em `main` repete a validação de fonte e testes, mas pula o build redundante da imagem de validação. A release, serializada, reserva uma tag SemVer e um commit filho contendo apenas a versão Maven/OpenAPI; testa, constrói ou reutiliza e escaneia a imagem efetiva antes de publicar.
4. O ambiente `quay-release` fica restrito a `main`, sem aprovação humana adicional. A publicação confirma o digest remoto e mantém tags de versão e `sha-<merge>`.
5. Somente a fonte que ainda é a ponta de `main`, com a maior versão reservada, atualiza `latest` e chama `hack/update-components.py` do checkout do Operator.
6. O updater agrupa os seis serviços no PR `feature/components` → `develop` do Operator, editando somente os pins em `internal/operands/settings.go`. Preserva outras imagens e mudanças da base, testa todos os pins e repete escritas concorrentes sem force-push, sem regredir versões nem aceitar digests diferentes para a mesma versão.
7. O PR para `develop` do Operator exige checks e branch atualizada. O bot não aprova nem mescla. Após a integração, abra manualmente um PR `develop` → `main` do Operator; depois do merge, o Operator publica suas imagens, bundle e catálogo. Uma assinatura OLM automática pode consumir a atualização de `stable`.

Em `develop` e `main`, `pedroarraes` revisa e faz o merge manual dos PRs, inclusive os próprios. Não há aprovação separada, e os checks continuam obrigatórios, sem bypass.

## Habilitação e ordem de entrega

- **Mescle primeiro as mudanças do updater no `develop` do Operator.** Os serviços executam o updater desse checkout; habilitá-los antes causa falha explícita, sem fallback para PRs individuais. A promoção de `develop` para `main` continua sendo um PR manual separado.
- Depois entregue as mudanças dos serviços por `feature/*` → `develop` → `main`.
- Preserve `QUAY_USERNAME`, `QUAY_PASSWORD` e `OPERATOR_TOKEN`. O token de atualização precisa de `Contents: read/write` e `Pull requests: read/write` no Operator; não são necessárias novas permissões de Actions.
- Mantenha PRs e checks obrigatórios, branch atualizada e tags imutáveis. Não habilite merge automático nem bypass administrativo.
- Antes de retirar revisores do ambiente, confira execuções aguardando aprovação: a retirada pode liberá-las imediatamente. Cancele ou decida explicitamente seu destino.
- PRs individuais existentes não são fechados nem mesclados pelo updater; reconcilie-os manualmente antes de aprovar versões antigas.

## Recuperação

Execute `CI and Quay release` por `workflow_dispatch` em `main`, informando em `source` o **SHA completo do merge original**. A execução retoma a versão reservada e pode recuperar a criação do PR após a publicação. Não apague nem mova tags e não use o SHA do commit filho de release.

Uma release histórica é publicada, mas não atualiza `latest` nem contribui para o PR do Operator. Se a fila compartilhada exceder o limite de tentativas por concorrência, a execução falha explicitamente: retome a mesma fonte depois.
