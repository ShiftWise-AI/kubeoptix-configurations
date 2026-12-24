Implemente com rigor a issue #<NUMERO_DA_ISSUE>.

# Diretrizes de Execução
1. **Leia antes de editar:** inspecione apenas os arquivos diretamente afetados pela issue (`src/main`, `src/test`, `pom.xml`, `src/main/resources/application.properties`) e as instruções/specs referenciadas (`#SPEC_*.md` / `.github/copilot-instructions.md`). Ignore `target/`, caches Maven (`.m2`), metadados de IDE, arquivos gerados e strings Base64.
2. **Escopo estrito:** altere somente o necessário para cumprir 100% dos critérios de aceite da issue. Não refatore código não relacionado e não introduza regressões em outros endpoints, provedores LLM ou scripts de deploy (`helm/postgresql`, `install.sh`, `post-install-cleanup.sh`).
3. **Edições cirúrgicas:** retorne apenas os diffs/trechos modificados. Zero explicações longas, zero etiquetas sociais, zero boilerplate ou comentários óbvios.
4. **Restrições técnicas obrigatórias (se aplicável à issue):**
   - Red Hat build of Quarkus `3.33.3.redhat-00001` e **JDK 25**, mantendo pacotes sob `com.shiftwise.ai.kubeoptix` e comentários em inglês.
   - Compatibilidade com **Native Image** (`@RegisterForReflection` em DTOs de serialização/deserialização dinâmica, sem reflexão desnecessária).
   - **Integração LLM:** preservar `thoughtSignature` em *tool calling* multi-turn (como campo irmão de `functionCall`, nunca aninhado), filtrar descoberta de modelos (`generateContent`, `inputTokenLimit >= 32768`, exclusão de modalidades não textuais) e nunca logar chaves/tokens ou prompts com segredos.
   - Preservar compatibilidade de schema com o banco `kubeoptix-db` e nunca remover secrets/PVCs do PostgreSQL automaticamente.
5. **Validação obrigatória antes de encerrar:** execute os testes relevantes (`JAVA_HOME=/usr/lib/jvm/java-25-openjdk PATH=/usr/lib/jvm/java-25-openjdk/bin:$PATH mvn test`), ou `helm lint ./helm/postgresql` / `bash -n install.sh post-install-cleanup.sh` se a issue tocar em deploy/scripts, e corrija qualquer falha encontrada.

# Formato de Saída Final
Apenas:
- Lista dos arquivos alterados (1 linha por arquivo)
- Comando(s) de validação executados + resultado (`PASS`/`FAIL`)
- Bloqueios ou pendências (apenas se existirem)