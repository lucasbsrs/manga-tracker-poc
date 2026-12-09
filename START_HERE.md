# Como usar no Codex
Copie docs/mvp para a raiz do repositório existente. Não substitua AGENTS.md nem os documentos da POC. Crie branch de trabalho após conferir git status.

Prompt inicial:
Leia AGENTS.md, README.md, toda documentação existente e docs/mvp. Analise o código real, migrations, testes e git HEAD. Compare o plano proposto com o que já existe; não duplique funcionalidades. Identifique divergências, riscos e dependências. Execute apenas M0.1, com banco de testes isolado e sem alterar código de negócio. Registre evidências em docs/mvp/PROGRESS.md. Apresente o plano ajustado e aguarde aprovação. Não contrate serviços, não faça push e não altere migrations aplicadas.

Prompt para cada tarefa:
Leia AGENTS.md e docs/mvp. Implemente somente a tarefa [ID] aprovada. Preserve contratos e dados existentes, execute testes relevantes e suíte completa quando possível. Registre comandos e resultados reais, impacto financeiro, riscos e rollback. Atualize PROGRESS.md. Pare antes da próxima tarefa.

Adendo sugerido ao AGENTS.md (mesclar, não sobrescrever):
- Orçamento recorrente total <= R$50/mês; nenhum serviço pago sem aprovação.
- Monólito modular, PostgreSQL, Angular estático e Compose; uma instância agendadora.
- Preservar IDs, migrations aplicadas e documentação da POC.
- Importar sob demanda; respeitar licença e rate limits; não armazenar páginas de mangá.
- Não marcar testes não executados como aprovados; não avançar fase sem aprovação.
