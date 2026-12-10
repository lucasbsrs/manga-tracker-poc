# Preparação do beta

O ambiente local pode ser usado para ensaios com dados sintéticos. A publicação do beta com metadados reais depende da autorização registrada na M0.2, da conclusão da observação e da decisão de cobertura. Em seguida, confira HTTPS, contato de privacidade, restauração, recuperação de conta e custo aprovado no ambiente escolhido. [Progresso do MVP](PROGRESS.md) · [Operação](OPERATIONS.md)

## Convites e feedback

Depois de liberar o beta, use uma base dedicada. Emita convites individuais com a conta administrativa em `POST /api/admin/invitations`. Distribua cada código em canal privado e tenha o contato de suporte definido antes de convidar 20–50 leitores pelo Bunker Animes. Informe que o beta é gratuito e que a cobertura pode variar por idioma.

Mensagem para revisão antes da divulgação

> Estamos testando o Manga Tracker, um catálogo para acompanhar lançamentos e organizar a leitura. Para participar, peça um convite individual. Depois de entrar, experimente buscar e seguir três mangás, conferir o histórico e marcar capítulos como lidos. Conte em qual tela algo funcionou ou travou e o que você esperava ver. Envie o feedback pelo contato indicado no convite.

Para registrar feedback, anote data, tela, procedimento, resultado esperado, resultado observado e frequência. Use o contato informado aos convidados e guarde o registro em acesso restrito. Remova códigos de convite e dados identificáveis do relatório agregado.

## Métricas

Ative `MANGA_BETA_METRICS_ENABLED=true` no ambiente isolado após informar a coleta no aviso de privacidade. O backend registra uma linha por conta leitora e semana UTC na primeira autenticação ou consulta de perfil da semana. O registro expira após a janela de 12 semanas, integra a exportação pessoal e é excluído com a conta. Use uma conta administrativa para operar o beta.

Execute o SQL agregado semanalmente pelo operador do PostgreSQL. A janela de retorno usa a última semana UTC completa.

```sh
docker compose -p manga-tracker-production --env-file /etc/manga-tracker/production.env -f compose.production.yaml \
  exec -T postgres psql -X -v ON_ERROR_STOP=1 -U manga_tracker -d manga_tracker < ops/beta-report.sql
```

- **Ativação.** Divida `following_three` por `enrolled`. O relatório usa a biblioteca atual no momento do levantamento. Registre separadamente a quantidade de convites enviados e aceitos.
- **Retorno semanal.** Divida `returned_last_week` por `active_previous_week`. Quando o denominador for zero, marque como indisponível.
- **Erros de catálogo.** Registre o total semanal de buscas e respostas 429 ou 5xx na métrica privada `http.server.requests`, filtrando `uri:/api/catalog/search` e a rota de busca legada do provedor, se utilizada. Agregue deltas por processo e anote reinícios entre amostras.
- **Custo real.** Registre faturas, domínio amortizado, renovação e backup em reais no mesmo período. O ambiente atual tem R$ 0 de custo adicional contratado.

Compare os dados com as metas exploratórias de 60% de ativação e 40% de retorno semanal. Antes de decidir sobre publicação, feche os incidentes críticos e registre a decisão de fonte, cobertura, segurança, recuperação de conta, restauração e orçamento. Sem coorte ou amostra válida, preserve a decisão pendente.
