#!/usr/bin/env bash
# Run from the HR backend repository. Argument is the reviewed Store backend checkout.
set -euo pipefail
store=$(realpath "${1:?Store checkout is required}")
hr=$PWD
mvn=${MVN:-mvn}
fixture="$hr/src/test/fixtures"
work=$(mktemp -d)
store_db=manager-cross-store-$$
hr_db=manager-cross-hr-$$
pid=
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; fi
  docker rm -f "$store_db" "$hr_db" >/dev/null 2>&1 || true
  rm -f "$hr/target/real-manager-session"
  rm -rf "$work"
}
trap cleanup EXIT
docker run -d --rm --name "$store_db" -p 127.0.0.1:55478:5432 -e POSTGRES_DB=store_fixture -e POSTGRES_PASSWORD=disposable-only postgres:16-alpine >/dev/null
docker run -d --rm --name "$hr_db" -p 127.0.0.1:55479:5432 -e POSTGRES_DB=manager_http_fixture -e POSTGRES_USER=manager_fixture -e POSTGRES_PASSWORD=disposable-only postgres:16-alpine >/dev/null
(cd "$store" && "$mvn" -q -DskipTests package)
java -jar "$store"/target/erp-store-*.jar --spring.datasource.url=jdbc:postgresql://127.0.0.1:55478/store_fixture --spring.datasource.username=postgres --spring.datasource.password=disposable-only --spring.jpa.hibernate.ddl-auto=validate --server.address=127.0.0.1 --server.port=18189 --server.forward-headers-strategy=framework --app.customer-portal.enabled=true --app.customer-portal.origin=https://store.test --app.cors.allowed-origins=https://store.test --app.customer-portal.hr-credentials.enabled=true --app.customer-portal.recovery.enabled=true --app.customer-portal.recovery.from=sender@example.test --spring.mail.host=127.0.0.1 --spring.mail.port=9 --spring.mail.properties.mail.smtp.connectiontimeout=500 --app.customer-registration.enabled=true --app.customer-registration.hr-base-url=http://127.0.0.1:18190 --ERP_STORE_HR_SHARED_TOKEN=fixture-customer-exclusive-private-token --app.store-manager.enabled=true --app.store-manager.company=test-company --app.store-manager.installation=test-store --app.store-driver.enabled=true --app.store-driver.assignment-company=test-company --app.store-driver.hr-base-url=http://127.0.0.1:18190 --ERP_STORE_HR_DRIVER_TOKEN=fixture-driver-exclusive-private-token --app.store-manager.hr-port=18192 --ERP_STORE_HR_MANAGER_TOKEN=fixture-manager-exclusive-private-token --ERP_STORE_MANAGER_LOOKUP_TOKEN=fixture-lookup-exclusive-private-token >"$work/store.log" 2>&1 &
pid=$!
for _ in {1..120}; do
  kill -0 "$pid"
  if curl -fsS -H 'Authorization: Bearer fixture-lookup-exclusive-private-token' http://127.0.0.1:18189/internal/v1/manager-trips/test-store/test-company/1 -o /dev/null 2>/dev/null; then break; fi
  sleep 1
done
docker exec -i "$store_db" psql -U postgres -d store_fixture -v ON_ERROR_STOP=1 < "$fixture/real_manager_store.sql"
"$mvn" -q -Dmanager.disposable-postgres=true -Dtest=RealStoreManagerIT test
python3 "$fixture/real_manager.py" outage
audit=$(docker exec "$store_db" psql -U postgres -d store_fixture -Atc "select version_before,version_after,change_reason from delivery_change_history where bread_delivery_id=1")
[[ "$audit" == '1|2|fixture corrected' ]]
reviews=$(docker exec "$store_db" psql -U postgres -d store_fixture -Atc "select string_agg(review_status,',' order by reconciliation_version) from delivery_reconciliation_review_history")
[[ "$reviews" == 'REJECTED,APPROVED' ]]
cash=$(docker exec "$store_db" psql -U postgres -d store_fixture -Atc 'select count(*),sum(amount) from delivery_payment where bread_delivery_id=1')
[[ "$cash" == '1|50.00' ]]
echo 'PASS one price change, two versioned decisions and unchanged cash'
kill "$pid"
wait "$pid" || true
java -jar "$store"/target/erp-store-*.jar --spring.datasource.url=jdbc:postgresql://127.0.0.1:55478/store_fixture --spring.datasource.username=postgres --spring.datasource.password=disposable-only --spring.jpa.hibernate.ddl-auto=validate --server.address=127.0.0.1 --server.port=18189 --server.forward-headers-strategy=framework --app.customer-portal.enabled=true --app.customer-portal.origin=https://store.test --app.cors.allowed-origins=https://store.test --app.store-manager.enabled=false >"$work/disabled.log" 2>&1 &
pid=$!
for _ in {1..120}; do
  kill -0 "$pid"
  if curl -s -o /dev/null http://127.0.0.1:18189/internal/v1/manager-trips/test-store/test-company/1; then break; fi
  sleep 1
done
status=$(curl -s -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer fixture-lookup-exclusive-private-token' http://127.0.0.1:18189/internal/v1/manager-trips/test-store/test-company/1)
[[ "$status" == 404 ]]
status=$(curl -s -o /dev/null -w '%{http_code}' -H 'Origin: https://store.test' -H 'X-Forwarded-Proto: https' -H 'Content-Type: application/json' -d '{"username":"manager@example.test","password":"fixture password"}' http://127.0.0.1:18189/api/auth/login)
[[ "$status" == 401 ]]
echo 'PASS disabled Manager bridge denies lookup and shared login'
