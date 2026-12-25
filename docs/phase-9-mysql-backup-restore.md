# Phase 9: MySQL backup and restore (PowerShell)

Run from the project folder with the stack up.

## Logical backup (recommended, consistent while running)
`powershell -ExecutionPolicy Bypass -File scripts\backup-db.ps1`
* `mysqldump --single-transaction` on InnoDB gives a consistent snapshot without stopping the app.
* The dump is created and gzip-tested inside the container and copied out with `docker compose cp` (PowerShell 5.1 redirection would corrupt it).
* Output: `backups\repoimpact-<timestamp>.sql.gz` and `.sha256`. Retention: newest 14 kept (`-Keep N`).

## Prove the backup restores (never touches the real database)
`powershell -ExecutionPolicy Bypass -File scripts\verify-backup-restore.ps1`
Checks the sha256, restores into a throw-away `mysql:8.4` container (random password, no port, no named volume), compares exact `COUNT(*)` per table with the live database, then removes the container. Counts can differ if data changed after the backup; run it right after a backup for an exact comparison.

## Volume backup (cold copy)
Stop writes first: `docker compose stop app`, then
`docker run --rm -v repoimpact_mysql-data:/data:ro -v ${PWD}\backups:/out alpine tar czf /out/mysql-volume-<date>.tar.gz -C /data .` then `docker compose start app`. Replace the volume name with the one shown by `docker volume ls`. Use the logical backup for routine work; the volume copy is for whole-instance recovery with the same MySQL major version.

## Restore into the real database (disaster recovery only)
1. `docker compose stop app`  2. take a fresh backup of the current state anyway  3. `docker compose exec -T mysql sh -c "mysql -uroot -p\"$MYSQL_ROOT_PASSWORD\" -e 'DROP DATABASE repoimpact; CREATE DATABASE repoimpact'"`  4. `docker compose cp backups\<file>.sql.gz mysql:/tmp/r.sql.gz`  5. `docker compose exec -T mysql sh -c "gunzip -c /tmp/r.sql.gz | mysql -uroot -p\"$MYSQL_ROOT_PASSWORD\" repoimpact"`  6. `docker compose start app`  7. check `/api/health` and `/api/analyses`.
Step 3 is destructive: do it only on purpose, never as part of testing.

## Handling and retention
Backups hold analysis data and repository names: keep `backups\` out of git (it is ignored), restrict folder access, encrypt before copying off the machine, keep 14 dailies plus a monthly copy elsewhere, and test a restore after any MySQL upgrade.
