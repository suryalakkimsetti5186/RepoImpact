@echo off
rem Phase 8 deployment verification. Run from the folder that contains docker-compose.yml, after creating .env from .env.example.
rem Needs Docker Desktop running. Never prints secret values. Details are written to verify-deployment.log (git-ignored).
set LOG=verify-deployment.log
echo Phase 8 deployment verification> %LOG%
if not exist .env ( echo FAIL: .env not found. Copy .env.example to .env and fill in the REQUIRED values.& exit /b 2 )

echo [1/6] docker info
docker info --format "{{.ServerVersion}}" >> %LOG% 2>&1 || ( echo FAIL: Docker engine not running& exit /b 1 )
echo [2/6] docker compose config
docker compose config --quiet >> %LOG% 2>&1 || ( echo FAIL: compose file or .env invalid, see %LOG%& exit /b 1 )
echo [3/6] docker compose build
docker compose build >> %LOG% 2>&1 || ( echo FAIL: image build failed, see %LOG%& exit /b 1 )
echo [4/6] docker compose up -d
docker compose up -d >> %LOG% 2>&1 || ( echo FAIL: compose up failed, see %LOG%& exit /b 1 )

echo [5/6] waiting up to 150 s for /api/health
set /a N=0
:wait
curl -fsS http://localhost:8080/api/health >> %LOG% 2>&1 && goto healthy
set /a N+=1
if %N% GEQ 30 goto unhealthy
timeout /t 5 /nobreak >nul
goto wait

:healthy
echo [6/6] database connectivity
docker compose exec -T mysql sh -c "mysqladmin ping -h 127.0.0.1 -uroot -p\"$MYSQL_ROOT_PASSWORD\" --silent" >> %LOG% 2>&1 && echo MySQL: ping OK
docker compose ps
echo PASS: application healthy. Stop with: docker compose down   (add -v to delete the database volume)
exit /b 0

:unhealthy
echo FAIL: not healthy after 150 s. The startup validation lists each problem with an action:
docker compose logs app --tail 60
exit /b 1
