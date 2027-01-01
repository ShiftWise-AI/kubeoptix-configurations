# Discovery: versionamento integral de documentos e rollback

> Documento histórico: as referências ao PostgreSQL e ao modelo anterior não descrevem o armazenamento atual.

## 1. Escopo e método

Esta análise cobre o estado atual observável em `kubeoptix-configurations`,
`kubeoptix-dashboard`, `kubeoptix-core-ai`, `kubeoptix-reporter`,
`kubeoptix-analyzer` e `kubeoptix-harvester`. Não foram encontrados arquivos
`#SPEC_*.md` aplicáveis. A issue é um discovery; este documento não implementa
o novo modelo.

## 2. Diagnóstico do comportamento atual

### 2.1 Fontes de verdade

| Objeto | Fonte atual | Evidência | Limitação |
| --- | --- | --- | --- |
| Identidade lógica | `Document.documentName` | `src/main/java/com/shiftwise/ai/kubeoptix/documents/Document.java:22` | Nome de arquivo é a chave primária e transporta identidade de negócio. |
| Metadados | Linha atual de `documents` e referências atuais para `authors`/`costumers_list` | `Document.java`, `Author.java`, `Customer.java` | Não existe snapshot por versão; alterar ou excluir uma pessoa altera ou invalida a interpretação histórica. |
| Versão | Linha de `versions` com `versionNumber`, `description` e `markdownContent` | `src/main/java/com/shiftwise/ai/kubeoptix/documents/Version.java:20-36` | A versão contém somente o relatório principal. |
| Conteúdo editável | Arquivo Markdown no volume do reporter | `kubeoptix-dashboard/src/App.tsx:322-379` | Escrita em disco e gravação da versão são operações separadas. |
| Apêndices | Arquivos atuais no diretório gerado pelo core-ai | `kubeoptix-core-ai/src/kubeoptix_core_ai/api/assessment.py:187-201` | Não são persistidos no modelo de versões. |
| Assets | PNGs gerados e incorporados como data URI no Markdown; diretório de assets também permanece em disco | `kubeoptix-core-ai/src/kubeoptix_core_ai/visualization/markdown.py:95` | Não existe manifesto ou vínculo de conteúdo/versão no banco. |
| ZIP | Arquivos atuais no diretório do core-ai | `kubeoptix-core-ai/api.py:876-907` | O pacote é montado no momento do download a partir de arquivos atuais. |
| PDF | Conteúdo da versão e metadados/pessoas lidos separadamente | `kubeoptix-reporter/src/api.py:107-249` | O conteúdo é histórico, mas os metadados e pessoas são re-resolvidos como dados atuais. |

### 2.2 Comportamento confirmado

1. `documents` usa `documentName` como chave primária e armazena título,
   gerente, uma string de cliente, um autor e um cliente por referência.
2. `versions` não possui restrição de unicidade para
   `(document, versionNumber)`, estado de publicação, marcador de versão
   vigente, número sequencial de banco, chave idempotente ou controle de
   concorrência.
3. `VersionsResource` obtém a última linha por `createdAt`, compara somente
   descrição e relatório e incrementa o número na aplicação. Duas publicações
   concorrentes podem calcular a mesma versão.
4. O dashboard representa múltiplos autores/clientes criando uma linha de
   documento por combinação `baseName::authorId::customerId`
   (`documentVersionService.ts:106,264-302`). Uma gravação percorre várias
   chamadas HTTP sequenciais; falha no meio deixa combinações divergentes.
5. O dashboard grava primeiro o Markdown no reporter e depois cria/atualiza os
   documentos e versões. Não há transação entre disco e banco.
6. `DocumentRequest` e `VersionRequest` são contratos separados. O número
   enviado pelo cliente não é confiável: `VersionsResource` o substitui por um
   número calculado no backend.
7. `PUT /versions/{id}` permite alterar conteúdo e associação histórica;
   `DELETE /versions/{id}` remove histórico. As versões atuais são mutáveis.
8. `GET /versions` devolve todas as linhas. O dashboard seleciona o maior número
   numérico entre combinações e reconstrói o conjunto de pessoas por união dos
   documentos atuais.
9. A exclusão do dashboard chama primeiro todos os documentos/versões do banco
   e depois o endpoint de disco. Não há semântica de rascunho, documento e
   histórico separada.
10. O reporter resolve um `documentName` de combinação, busca um documento
    atual, depois autores/clientes atuais e o logo atual. PDF histórico não
    reproduz integralmente os metadados e assets daquela publicação.
11. O core-ai gera relatório, apêndice e ZIP. As imagens locais são
    transformadas em referências Base64 no Markdown, mas o ZIP não inclui a
    pasta física de assets. Isso melhora a autonomia quando a incorporação foi
    concluída, sem constituir um manifesto de versão nem cobrir futuros tipos
    de asset.
12. O analyzer mantém um fluxo alternativo de geração e incorporação de assets.
    Se ainda for exposto em produção, deve consumir o mesmo contrato de pacote;
    hoje não há integração dele com o banco de versões.
13. O harvester produz evidências de coleta, não persiste documentos ou versões.
    Não há impacto direto nele.

### 2.3 Lacunas por critério

| Critério | Situação atual | Consequência |
| --- | --- | --- |
| Identidade do conjunto documental | Várias linhas físicas simulam autores/clientes múltiplos. | Não existe uma identidade transacional única. |
| Snapshot de metadados | Ausente. | Versões antigas mudam de significado quando pessoa/documento atual muda. |
| Report + apêndices | Somente report no banco. | Histórico parcial. |
| Assets | Data URI incidental ou arquivo atual. | Sem garantia de integridade, enumeração ou retenção por versão. |
| Imutabilidade | Versões podem ser alteradas/excluídas. | Auditoria e reprodução histórica não confiáveis. |
| Rollback | Ausente. | Não há recuperação integral ou parcial. |
| Concorrência | Não há bloqueio ou versão esperada. | Colisões e estados parcialmente gravados. |
| Idempotência | Ausente. | Retry pode gerar duplicatas. |
| ZIP/PDF coerentes | ZIP usa disco atual; PDF combina histórico e dados atuais. | Saídas diferentes podem misturar épocas. |
| Migração histórica | Não há marcadores de completude/proveniência. | Conteúdo ausente não pode ser reconstruído e deve ser explicitamente marcado. |

## 3. Recomendação

### 3.1 Identidade e modelo

Usar um `document_id` UUID interno como identidade estável e manter `name` como
identificador de negócio único e imutável. Os endpoints antigos baseados em
`documentName` permanecem como aliases temporários, mas retornam o UUID canônico.
Não codificar autor, cliente, versão ou nome de arquivo no identificador.

Manter metadados voltados ao documento atual em `documents`; toda publicação
recebe uma cópia independente em `document_versions`.

#### Tabelas propostas

```text
documents
  id uuid pk
  name varchar not null unique
  title varchar not null
  description text not null
  project_manager varchar not null
  current_version_id uuid null
  created_at timestamptz not null
  updated_at timestamptz not null
  deleted_at timestamptz null

document_drafts
  id uuid pk
  document_id uuid not null references documents
  metadata jsonb not null
  expected_current_version_id uuid null
  updated_at timestamptz not null
  updated_by varchar not null
  unique (document_id)

document_versions
  id uuid pk
  document_id uuid not null references documents
  sequence bigint not null
  version_label varchar not null
  parent_version_id uuid null references document_versions
  restored_from_version_id uuid null references document_versions
  metadata_snapshot jsonb not null
  manifest_sha256 varchar(64) not null
  size_bytes bigint not null
  completeness_status varchar not null
  provenance varchar not null
  created_at timestamptz not null
  created_by varchar not null
  unique (document_id, sequence)
  check (sequence > 0)

document_version_components
  id uuid pk
  version_id uuid not null references document_versions
  component_type varchar not null
  logical_path varchar not null
  ordinal integer not null default 0
  media_type varchar not null
  content_text text null
  storage_uri varchar null
  sha256 varchar(64) not null
  size_bytes bigint not null
  metadata jsonb not null
  unique (version_id, logical_path)
  check (
    (content_text is not null and storage_uri is null)
    or (content_text is null and storage_uri is not null)
  )

document_version_operations
  id uuid pk
  document_id uuid not null references documents
  idempotency_key varchar not null
  operation_type varchar not null
  version_id uuid null references document_versions
  created_at timestamptz not null
  unique (document_id, idempotency_key)
```

O `metadata_snapshot` deve conter valores de exibição, e não apenas chaves:

```json
{
  "title": "...",
  "description": "...",
  "projectManager": "...",
  "customer": {
    "displayName": "...",
    "referenceIds": ["uuid"]
  },
  "authors": [
    {
      "referenceId": "uuid",
      "name": "...",
      "position": "...",
      "email": "..."
    }
  ],
  "status": "published",
  "locale": "pt-BR"
}
```

IDs externos são úteis para auditoria, mas a reprodução depende dos valores
copiados. O modelo permite múltiplos autores/clientes sem criar documentos
duplicados. Mudanças em `authors` e `costumers_list` não podem retroagir.

### 3.2 Componentes e manifesto

Cada versão possui exatamente um componente `report`, zero ou mais
`appendix` e zero ou mais `asset`. O manifesto é a lista ordenada e imutável de
`document_version_components`, incluindo `logical_path`, MIME type, tamanho,
SHA-256 e origem. Markdown e anexos textuais ficam em `content_text`; binários
ficam em armazenamento de objetos.

ZIP e PDF devem receber um `versionId` e consultar somente componentes daquele
manifesto. A ausência de um componente obrigatório produz `INCOMPLETE_VERSION`,
nunca fallback silencioso para arquivo/metadata atual.

### 3.3 Armazenamento

| Alternativa | Vantagens | Riscos | Avaliação |
| --- | --- | --- | --- |
| Texto e `bytea` no PostgreSQL | Uma transação; backup/restauração simples e coerente. | Crescimento do banco, replicas e downloads grandes; limites operacionais. | Adequada para Markdown, manifestos e assets pequenos. |
| PVC/volume compartilhado | Simples com a infraestrutura atual. | Escrita externa à transação, parcialidade, entrega multipod, GC e backup em paralelo. | Evitar como fonte autoritativa histórica. |
| Object storage/S3 + metadados no PostgreSQL | Conteúdo imutável, endereçamento por hash, retenção e escala independentes. | Integração nova, backup coordenado e ciclo de blobs órfãos. | Recomendado para binários; escolha depende de disponibilidade operacional. |

Recomendação: PostgreSQL para manifesto e textos; object storage para binários,
com chave `sha256/mediaType` e escrita antes da transação. Blobs pré-escritos
não referenciados são recuperados por GC depois de uma janela de segurança. Se
não houver object storage aprovado, usar `bytea` no PostgreSQL como primeira
etapa coerente e evitá-lo no volume do reporter.

Backup, retenção e exclusão devem abranger banco e blob store como um único
domínio lógico. Versões publicadas não são removidas por exclusão de documento;
soft delete e retenção administrativa são ações separadas.

### 3.4 Semântica de versão

- Rascunho é mutável, único por documento e não recebe número.
- Publicar cria uma versão imutável e incrementa `sequence` sob bloqueio da
  linha `documents`.
- `version_label` é apresentado como `0.1`, `0.2`, etc.; o cálculo não usa
  `createdAt`.
- `current_version_id` é atualizado na mesma transação da publicação.
- Versões incompletas não podem ser publicadas.
- Publicada uma versão, `PUT` e `DELETE` não são permitidos. Correção sempre
  cria uma nova versão.
- Rollback cria nova versão cujo parent é a vigente e cujo
  `restored_from_version_id` aponta para a escolhida. O histórico não é refeito
  e restauração não altera a versão antiga.
- Rollback parcial não é recomendado nesta fase. Todos os componentes,
  metadados e identificadores de assets da versão são restaurados juntos. A
  criação de uma versão parcial requer um fluxo explícito de edição, não a
  operação de rollback.
- Restauração exige confirmar a diferença para a versão vigente e substituir o
  rascunho pendente somente após confirmação.

### 3.5 Concorrência e atomicidade

1. O cliente envia `If-Match`/`expectedCurrentVersionId` ao publicar ou
   restaurar.
2. O serviço bloqueia a linha `documents` e verifica a versão corrente.
3. Dentro da mesma transação: grava versão, componentes, operação
   idempotente e `current_version_id`.
4. Se a versão esperada divergir, responder `409 VERSION_CONFLICT`.
5. `Idempotency-Key` obrigatório em publicação/restauração; repetir a operação
   devolve a mesma versão, sem nova sequência.
6. Uploads externos são content-addressed; um orphan pode existir, mas nunca
   pode produzir uma versão parcialmente referenciada.
7. O dashboard faz uma única chamada agregada para salvar o conjunto. Nenhuma
   limpeza de arquivo em disco participa da publicação.

### 3.6 Auditoria e autorização

Registrar autor da operação, data UTC, usuário ou serviço de origem,
`parentVersionId`, `restoredFromVersionId`, idempotência e resumo do manifesto.
Logs não contêm conteúdo Markdown, segredos ou dumps.

Permissões mínimas:

| Ação | Permissão sugerida |
| --- | --- |
| Listar/consultar/exportar | `document:read` |
| Alterar rascunho | `document:edit` |
| Publicar/restaurar | `document:publish` |
| Excluir/arquivar documento | `document:delete` |
| Purgar versão por retenção | `document:admin` |

## 4. Contratos propostos

### Criação e consulta

```http
POST /documents
GET  /documents/{documentId}
GET  /documents/by-name/{encodedName}
PUT  /documents/{documentId}/draft
GET  /documents/{documentId}/draft
POST /documents/{documentId}/versions
GET  /documents/{documentId}/versions
GET  /documents/{documentId}/versions/{versionId}
GET  /documents/{documentId}/versions/{versionId}/manifest
POST /documents/{documentId}/versions/{versionId}/compare
POST /documents/{documentId}/versions/{versionId}/restore
GET  /documents/{documentId}/versions/{versionId}/archive
GET  /documents/{documentId}/versions/{versionId}/pdf
DELETE /documents/{documentId}
```

Exemplo de publicação:

```json
{
  "expectedCurrentVersionId": "uuid-ou-null",
  "description": "Publicação inicial",
  "metadata": {
    "title": "Relatório",
    "projectManager": "Nome",
    "customer": { "displayName": "Cliente", "referenceIds": ["uuid"] },
    "authors": [{ "referenceId": "uuid", "name": "Nome", "position": "Cargo", "email": "email" }]
  },
  "components": [
    { "type": "report", "path": "report.md", "mediaType": "text/markdown", "uploadId": "..." },
    { "type": "appendix", "path": "appendix.md", "ordinal": 1, "mediaType": "text/markdown", "uploadId": "..." },
    { "type": "asset", "path": "assets/chart.png", "mediaType": "image/png", "uploadId": "..." }
  ]
}
```

Resposta:

```json
{
  "id": "uuid",
  "documentId": "uuid",
  "sequence": 1,
  "versionLabel": "0.1",
  "manifestSha256": "sha256",
  "completenessStatus": "complete",
  "current": true,
  "createdAt": "2026-01-01T00:00:00Z"
}
```

### Compatibilidade

- Manter temporariamente `POST/PUT /documents`, `/versions` e os recursos de
  pessoas.
- Adaptar clientes antigos para a API agregada por trás dos endpoints
  existentes, sem duplicar documentos por combinação.
- Interpretar `versionNumber` legado apenas na resposta. O cliente novo usa
  `versionId` e `sequence`.
- Adicionar cabeçalhos `ETag`, `Location` e `Idempotency-Key`.
- Remover aliases somente em uma versão major e depois de telemetria provar
  ausência de consumidores.

### Erros estáveis

| HTTP | Código | Uso |
| --- | --- | --- |
| 400 | `INVALID_MANIFEST` | Tipo, path, MIME, ordinal ou duplicidade inválida. |
| 404 | `DOCUMENT_NOT_FOUND` / `VERSION_NOT_FOUND` | Identificador inexistente. |
| 409 | `VERSION_CONFLICT` | Versão corrente mudou. |
| 409 | `IDEMPOTENCY_CONFLICT` | Mesma chave usada com outro payload. |
| 412 | `DRAFT_CHANGED` | Rascunho diverge do `ETag` esperado. |
| 422 | `CHECKSUM_MISMATCH` | Upload/manifesto não coincide. |
| 422 | `INCOMPLETE_VERSION` | Report ou componente obrigatório ausente. |
| 503 | `CONTENT_STORE_UNAVAILABLE` | Banco/object store indisponível sem fallback. |

## 5. Migração dos dados existentes

1. Introduzir as novas tabelas sem remover as antigas.
2. Inferir `baseName` removendo o sufixo legado
   `::<authorUuid>::<customerUuid>`.
3. Agrupar combinações pelo `baseName` em um `document`.
4. Para cada grupo de `Version.versionNumber`, comparar
   `description` e `markdownContent`:
   - iguais: criar uma única versão e uma lista de autores/clientes;
   - divergentes: manter as linhas como origens distintas de migração, criar
     versões separadas de quarentena e não apontar uma como histórica
     confiável sem decisão administrativa.
5. Copiar os metadados atuais das combinações no snapshot somente com
   `provenance: migrated-current-metadata` e
   `metadataHistoricallyReliable: false`.
6. Criar apenas o componente `report` para histórico legado. Marcar apêndices e
   assets como `not-captured`; não inferir sua presença a partir de arquivos
   atuais.
7. Não fabricar `currentVersionId` quando há números duplicados com conteúdo
   divergente. Exigir reconciliação e deixar o documento em modo de migração.
8. Se houver arquivo atual de apêndice/asset, ele pode ser oferecido como
   anexação manual de migração, mas nunca anexado silenciosamente a todas as
   versões.
9. Após validação de contagens/checksums e janela de leitura dual, tornar a API
   nova primária e bloquear escrita antiga.
10. Manter tabelas legadas somente para rollback de migração durante a retenção
    aprovada; purga posterior é uma operação administrativa separada.

### Limitações históricas explícitas

- A composição exata de autores/clientes por versão é desconhecida.
- Título, gerente e cliente históricos podem não ser recuperáveis.
- Apêndices e assets antigos não podem ser inferidos de forma confiável.
- O relacionamento entre uma versão parcialmente gravada e sua combinação é
  ambíguo quando os números divergem.
- Logos e configurações globais usados em PDFs antigos não são recuperáveis.

## 6. Experiência de usuário

### Histórico

A tela do documento passa a mostrar:

- versão atual, versão visualizada e estado do rascunho;
- linha do tempo com autor, data, número e origem da restauração;
- badges de completude/proveniência para dados migrados;
- visualização do manifesto;
- comparação lado a lado de metadados, report, apêndices e lista de assets;
- exportação ZIP/PDF sempre associada à versão explicitamente selecionada.

### Publicação

Salvar rascunho deixa de publicar uma versão. O usuário seleciona "Publicar
versão", recebe resumo dos componentes e usa a versão corrente esperada. A
edição de report e apêndices permanece separada na UI, mas o botão de
publicação agrega todo o snapshot em uma chamada.

### Rollback

1. Usuário seleciona uma versão completa.
2. UI apresenta diff de metadados/componentes, versão corrente e impacto.
3. Se existe rascunho pendente, requer escolha: preservar para depois ou
   substituir. "Substituir" é confirmação explícita.
4. Backend restaura como nova versão.
5. UI abre a nova versão e mantém a anterior no histórico.

### Exclusão

- "Descartar rascunho" remove somente `document_drafts`.
- "Arquivar documento" oculta o documento ativo e preserva histórico.
- "Excluir documento" é soft delete com política de retenção.
- "Purgar histórico" é administrativo e nunca é executado automaticamente
  por UI, script de deploy, helm ou cleanup.

## 7. Matriz de impacto

| Repositório | Camada/tabelas/APIs/telas | Impacto |
| --- | --- | --- |
| `kubeoptix-configurations` | Entidades, schema, transactions, resources REST/OpenAPI | **Primário.** Nova identidade UUID, draft, versão imutável, componentes, manifesto, idempotência, bloqueio, aliases legados e migração. |
| `kubeoptix-dashboard` | `documentVersionService`, tela de relatórios, editor, downloads | **Alto.** Remover simulação por combinações, salvar conjunto em uma chamada, consumir histórico/diffs/rollback e enviar `versionId` a ZIP/PDF. |
| `kubeoptix-core-ai` | geração de report/apêndice/assets e endpoints de ZIP | **Alto.** Gerar/entregar manifesto e componentes; deixar de montar download histórico a partir do diretório atual. |
| `kubeoptix-reporter` | resolução de metadata/conteúdo e renderização PDF | **Alto.** Ler um snapshot de versão único; não combinar `/versions`, `/documents`, `/authors` e logo atual. |
| `kubeoptix-analyzer` | gerador alternativo de report/assets | **Condicional.** Se ainda produzir artefatos atendidos pela plataforma, alinhar o pacote ao manifesto e ao upload/versionamento. Não deve escrever diretamente tabelas. |
| `kubeoptix-harvester` | coleta/evidência | **Sem alteração no domínio.** Pode continuar como origem de evidência consumida antes da geração; versionar assets deriva do core-ai/dashboard. |

Dependências de implementação:

```text
configurations: schema + API agregada
  -> core-ai: adaptador de componentes/manifesto
  -> reporter: snapshot único de versão
  -> dashboard: nova UX e migração do cliente
  -> migração de dados legados
  -> cutover e desativação dos aliases
```

## 8. Decomposição sugerida

| Incremento | Repositório | Estimativa | Dependências |
| --- | --- | --- | --- |
| 1. Schema e migração aditiva | configurations | 5-8 dias | Decisão de armazenamento/retention. |
| 2. Serviço transacional de draft/publicação/manifests | configurations | 8-12 dias | Incremento 1. |
| 3. Leitura/histórico/compare/rollback e aliases | configurations | 5-7 dias | Incremento 2. |
| 4. Adaptador de geração, upload e pacote | core-ai | 3-5 dias | Contrato de manifesto. |
| 5. PDF por snapshot | reporter | 3-4 dias | Endpoint de snapshot. |
| 6. Dashboard de versão/histórico/rollback | dashboard | 7-10 dias | Incrementos 3-5. |
| 7. Migração, reconciliação e cutover | configurações + operação | 5-8 dias | Todos os anteriores. |

Estimativas são ordens de grandeza de engenharia sem incluir decisões externas
de storage, identidade/autorização e reconciliação manual de legado.

## 9. Plano de testes

### Integridade do conjunto

- Publicar report + dois apêndices + três assets e obter o mesmo manifesto em
  banco, ZIP e PDF.
- Alterar o arquivo de disco depois da publicação; histórico deve permanecer
  byte a byte idêntico.
- Alterar dados atuais de autor, cliente, logo e documento; exportações
  históricas devem conservar o snapshot.
- Rejeitar path duplicado, MIME não permitido, checksum inválido, report
  ausente e asset órfão.

### Concorrência e falhas

- Duas publicações com a mesma versão esperada: uma vence, a outra recebe 409.
- Repetir `Idempotency-Key` com mesmo payload: mesma versão; com payload
  diferente: 409.
- Falha após upload e antes da transação: nenhuma versão parcial; blob órfão
  pode ser coletado.
- Falha ao atualizar `current_version_id`: rollback integral da transação.
- Reinício/crash entre criação de rascunho, upload, publicação e export.

### Restauração

- Rollback restaura report, apêndices, assets e todos os metadados em uma nova
  versão e não modifica a origem.
- Rollback com rascunho pendente exige decisão explícita.
- Rollback concorrente usa a mesma proteção da publicação.
- Versão incompleta ou migrada sem confiabilidade não pode ser restaurada sem
  reconciliação.

### Migração

- Documento com uma combinação, múltiplas combinações iguais e múltiplas
  combinações divergentes.
- Número legado numérico, não numérico, repetido e ausente.
- Cliente/autor alterado ou removido após versões legadas.
- Versões sem apêndice/asset, com arquivo atual coincidente e com arquivo atual
  potencialmente de outra época.
- Contagem de documentos/versões antes/depois, checksums de relatório e
  reconciliação explícita de conflitos.

### APIs e UI

- Cliente legado grava somente um documento lógico e obtém resposta compatível.
- Client novo usa `versionId` sem depender de `versionNumber` float.
- Histórico indica vigente, visualizada, incompleta e restaurada.
- Comparação e confirmação de rollback são acessíveis e não expõem conteúdo em
  logs.
- ZIP/PDF de versão antiga não realizam chamadas para resolver metadados
  atuais ou ler arquivo atual com o mesmo nome.

## 10. Riscos e decisões pendentes

### Riscos

1. Dados legados não permitem reconstruir o snapshot inteiro.
2. Object storage introduz consistência/backup entre dois sistemas.
3. Base64 aumenta o texto persistido e o custo de PDF/ZIP.
4. Migração pode revelar versões duplicadas que nunca foram um conjunto único.
5. Clientes ainda podem depender da nomenclatura com `::`.
6. O tamanho de retenção de PDFs/ZIPs e blobs precisa de política financeira e
   operacional.

### Decisões necessárias antes da implementação

1. Escolher object storage ou `bytea` para assets binários.
2. Aprovar retenção, soft delete, purge administrativo e SLA de backup
   coordenado.
3. Definir qual catálogo de versão local usa `0.x` ou passa a aceitar labels.
4. Definir política final para versões legadas conflitantes.
5. Confirmar se `kubeoptix-analyzer` ainda é um produtor ativo.
6. Definir identidade/autoria real em vez de `updated_by varchar` no esquema
   inicial, de acordo com o mecanismo de autenticação adotado.

## 11. Conclusão

A recomendação é substituir a associação de múltiplas linhas por uma entidade
documental única, manter rascunho mutável separado e publicar snapshots
imutáveis com manifesto verificável. Rollback deve criar uma nova versão
integral. ZIP e PDF precisam consumir a mesma versão por ID, sem resolver
conteúdo, metadados ou assets atuais. A migração legada deve ser aditiva e
marcar explicitamente o que não pode ser reconstruído, sem fabricar integridade
histórica.
