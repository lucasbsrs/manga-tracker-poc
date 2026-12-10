# Operação do MVP

## Produção e deploy

Use Docker Engine e Compose v2 em Linux. Caddy publica HTTP e HTTPS. O PostgreSQL usa um volume persistente em rede interna. O Actuator escuta somente no loopback do contêiner Java na porta 8081. O Caddy descarta as rotas públicas do Actuator. Mantenha uma instância do backend e do scheduler por ambiente.

1. Configure DNS e firewall para liberar 80 e 443. Em produção, preencha `MANGA_DOMAIN` com o hostname e mantenha `MANGA_TLS_DIRECTIVE` vazio para HTTPS automático.
2. Salve uma senha forte em arquivo fora do repositório. Defina `MANGA_DATABASE_PASSWORD_FILE` no arquivo de ambiente baseado em [production.env.example](../../ops/production.env.example). O Docker Compose local monta os secrets como arquivos. Permita leitura apenas pelos usuários dos contêineres que recebem o arquivo e proteja seu diretório de origem contra leitura no host.
3. Passe a CI na branch padrão. Configure o ambiente GitHub `production` com revisão obrigatória quando o plano permitir. Um mantenedor despacha manualmente **Publicar imagens do MVP** na branch padrão. O workflow publica AMD64 e ARM64 no GHCR com tag do commit e registra os digests. Use esses digests em um novo arquivo de ambiente. Para pacotes privados, autentique o host no GHCR com permissão de leitura.
4. Revise as migrations e confirme que a versão anterior funciona com o esquema resultante. Guarde os arquivos de ambiente da versão anterior e da candidata. Configure o destino de backup e execute `bash ops/deploy.sh deploy` com `MANGA_ENV_FILE` apontando para a candidata e `MANGA_PUBLIC_URL` apontando para o HTTPS público.
5. O script busca as imagens, faz um backup criptografado externo antes de iniciar a candidata, aguarda os healthchecks e roda o smoke test. Após aprovação do smoke, use o arquivo candidato como referência para as rotinas de operação.

Para rollback de imagens, selecione o arquivo anterior em `MANGA_ENV_FILE` e execute `bash ops/deploy.sh rollback`. Preserve o esquema em rollback compatível. Para uma alteração incompatível, interrompa as escritas e valide o backup em outro banco antes de trocar a conexão. Compare os dados gravados após o backup antes de decidir se é necessário recuperá-los.

Para ensaio local, defina `MANGA_DOMAIN=localhost`, `MANGA_TLS_DIRECTIVE=tls internal`, `MANGA_BIND_IP=127.0.0.1`, `MANGA_HTTP_PORT=18087` e `MANGA_HTTPS_PORT=18443`. Copie `/data/caddy/pki/authorities/local/root.crt` do contêiner Caddy e informe o arquivo em `MANGA_CA_CERT` para o smoke. Em produção o smoke usa a cadeia pública confiável. A emissão pública depende do DNS e do servidor aprovados.

## Backup e restauração

Em um host de backup distinto, configure um usuário SSH com acesso ao diretório exclusivo do projeto e uma quota inicial de disco. No servidor da aplicação, instale `age`, OpenSSH e registre a chave de host SSH autenticada. Defina `MANGA_BACKUP_HOST` e `MANGA_BACKUP_DIR`. As opções `MANGA_BACKUP_PORT`, `MANGA_BACKUP_SSH_KEY` e `MANGA_BACKUP_KNOWN_HOSTS` permitem separar a identidade e o arquivo de hosts conhecidos. Defina `MANGA_BACKUP_RECIPIENT` com a chave pública age. Guarde a chave privada fora do servidor de produção.

`bash ops/backup.sh` transmite `pg_dump -Fc` para age e publica o arquivo criptografado por SSH. O destino mantém os 7 dumps diários mais recentes e uma cópia por semana por 4 semanas. Agende a rotina no UTC e serialize execuções. Exemplo de entradas do crontab para um host em UTC com os parâmetros exportados por um arquivo de operação protegido:

```cron
0 3 * * * /bin/bash -c 'set -a; source /etc/manga-tracker/ops.env; set +a; flock /var/lock/manga-tracker-backup.lock bash /opt/manga-tracker/ops/backup.sh'
*/15 * * * * /bin/bash -c 'set -a; source /etc/manga-tracker/ops.env; set +a; bash /opt/manga-tracker/ops/status.sh'
```

Faça o ensaio de restauração em host de recuperação com a chave privada em `MANGA_BACKUP_IDENTITY`. Execute `bash ops/restore.sh <arquivo.dump.age> restore_ensaio`. O script autentica o arquivo criptografado, cria um banco separado e carrega o dump numa transação. Valide tabelas, contagens de amostra, Flyway e acesso da aplicação antes de promover qualquer réplica restaurada. Metas iniciais de RPO de 24 h e RTO de 4 h.

## Capacidade e monitoramento

`bash ops/status.sh` verifica a interface, API e fronteira do Actuator via HTTPS, registra uso dos contêineres e do volume, idade do último sync, obras vencidas, falhas e idade do backup externo. Conecte erros do cron ao canal operacional. A ausência de backup por mais de 24 h produz saída de erro. Analise obras atrasadas considerando a cadência e o cooldown da fonte.

O Compose limita a memória dos contêineres e roda logs com três arquivos de até 10 MB por serviço. Dimensione a partição Docker e o destino remoto com quotas próprias. Verifique espaço livre antes de deploy e restore, com alerta a partir de 80% de ocupação. Evite reutilizar o volume de produção em ensaios.

Para medir latência, suba uma pilha em loopback com a CA local do Caddy configurada em `NODE_EXTRA_CA_CERTS`. Use um banco de teste, uma fonte simulada e dez contas sintéticas em JSON fora do Git, cada uma com `login` e `password`. Execute `MANGA_LOAD_USERS=/caminho/contas.json node ops/load.mjs`. O ensaio mede p95 com dez sessões em paralelo e usa somente endpoints locais. Registre `docker stats`, espaço em disco e execuções do scheduler no mesmo intervalo.
