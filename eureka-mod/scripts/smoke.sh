#!/usr/bin/env bash
# EurekaMod smoke test - exercises the Eureka REST protocol and the admin API.
# Prerequisites: server running at http://localhost:8761 (java -jar server/target/devhelper-server.jar)
# Usage: bash scripts/smoke.sh
set -u
BASE="${BASE:-http://localhost:8761}"
PASS=0; FAIL=0

check() { # check <name> <expected> <actual>
  if [ "$2" = "$3" ]; then
    echo "PASS  $1 ($3)"; PASS=$((PASS+1))
  else
    echo "FAIL  $1 (expected $2, got $3)"; FAIL=$((FAIL+1))
  fi
}

APP=SMOKEAPP
INST=smoke-i-1
REG_BODY='{"instance":{"instanceId":"smoke-i-1","hostName":"smokehost","app":"SMOKEAPP","ipAddr":"10.9.9.9","status":"UP","overriddenStatus":"UNKNOWN","port":{"$":18080,"@enabled":"true"},"securePort":{"$":443,"@enabled":"false"},"countryId":1,"dataCenterInfo":{"@class":"com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo","name":"MyOwn"},"vipAddress":"smokeapp","lastDirtyTimestamp":"1700000000000"}}'

# ---- Eureka REST protocol ----
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/eureka/apps/$APP" \
  -H "Content-Type: application/json" -H "Accept: application/json" -d "$REG_BODY")
check "register -> 204" 204 "$code"
sleep 1

json=$(curl -s -H "Accept: application/json" "$BASE/eureka/apps")
echo "$json" | grep -q '"apps__hashcode"' && hc=ok || hc=missing
check "GET /apps contains apps__hashcode" ok "$hc"
echo "$json" | grep -q "\"app\":\"$APP\"" && seen=ok || seen=missing
check "GET /apps contains $APP" ok "$seen"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$BASE/eureka/apps/$APP/$INST")
check "heartbeat known instance -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$BASE/eureka/apps/$APP/no-such-id")
check "heartbeat unknown instance -> 404" 404 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/eureka/apps/delta" -H "Accept: application/json")
check "GET /apps/delta -> 200" 200 "$code"

xml=$(curl -s -H "Accept: application/xml" "$BASE/eureka/apps")
echo "$xml" | grep -q "<applications>" && x=ok || x=missing
check "XML /apps root element" ok "$x"

# ---- Admin API: manual service ----
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/admin/api/manual" \
  -H "Content-Type: application/json" \
  -d '{"appName":"smokemanual","ipAddr":"10.9.9.10","port":18081,"metadata":{"env":"smoke"}}')
check "admin add manual service -> 200" 200 "$code"

eternal=$(curl -s -H "Accept: application/json" "$BASE/eureka/apps" \
  | grep -c '"durationInSecs":2147483' || true)
[ "$eternal" -gt 0 ] && c=ok || c=missing
check "manual instance has max-safe lease (2147483s)" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/admin/api/manual" \
  -H "Content-Type: application/json" -d '{"appName":"smokemanual","ipAddr":"10.9.9.10","port":18081}')
check "duplicate instanceId -> 409" 409 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/admin/api/manual" \
  -H "Content-Type: application/json" -d '{"appName":"bad name!","ipAddr":"1.2.3.4","port":1}')
check "invalid appName -> 400" 400 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$BASE/admin/api/manual/SMOKEMANUAL/SMOKEMANUAL:10.9.9.10:18081/status?value=DOWN")
check "manual status -> DOWN -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$BASE/admin/api/manual/SMOKEMANUAL/SMOKEMANUAL:10.9.9.10:18081/status?value=UP")
check "manual status -> UP -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/admin/api/instance/$APP/$INST/status?value=OUT_OF_SERVICE")
check "status override on any instance -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$BASE/admin/api/instance/$APP/$INST/status?value=UP")
check "restore status override -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$BASE/admin/api/manual/SMOKEMANUAL/SMOKEMANUAL:10.9.9.10:18081")
check "admin delete manual service -> 200" 200 "$code"

# ---- cleanup ----
code=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$BASE/eureka/apps/$APP/$INST")
check "cancel registration -> 200" 200 "$code"

echo "----------------------------------------"
echo "passed=$PASS failed=$FAIL"
[ "$FAIL" = 0 ]

# ---- MQ module (RocketMQ-compatible in-memory broker) ----
code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/admin/api/mq/status")
check "mq status -> 200" 200 "$code"

started=$(curl -s "$BASE/admin/api/mq/status" | grep -c '"started":true' || true)
[ "$started" -gt 0 ] && c=ok || c=down
check "mq broker started" ok "$c"

msgId=$(curl -s -X POST "$BASE/admin/api/mq/send" -H "Content-Type: application/json" \
  -d '{"topic":"smoke-mq-topic","tag":"smoke","body":"smoke-body-'$RANDOM'"}' \
  | sed -n 's/.*"msgId":"\([^"]*\)".*/\1/p')
[ -n "$msgId" ] && c=ok || c=missing
check "mq manual send returns msgId ($msgId)" ok "$c"

listed=$(curl -s "$BASE/admin/api/mq/topics" | grep -c '"smoke-mq-topic"' || true)
[ "$listed" -gt 0 ] && c=ok || c=missing
check "mq topic listed with offsets" ok "$c"

readable=$(curl -s "$BASE/admin/api/mq/messages?topic=smoke-mq-topic&queueId=0&limit=10" | grep -c "smoke-body" || true)
# 消息可能被轮询到其它队列，任何队列能读到才算数
if [ "$readable" -gt 0 ]; then
  c=ok
else
  readable=0
  for q in 0 1 2 3 4 5 6 7; do
    n=$(curl -s "$BASE/admin/api/mq/messages?topic=smoke-mq-topic&queueId=$q&limit=10" | grep -c "smoke-body" || true)
    readable=$((readable+n))
  done
  [ "$readable" -gt 0 ] && c=ok || c=missing
fi
check "mq message readable via admin" ok "$c"

# ---- JOB module (XXL-Job 2.3.0-compatible manual scheduler) ----
code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/admin/api/job/status")
check "job status -> 200" 200 "$code"

enabled=$(curl -s "$BASE/admin/api/job/status" | grep -c '"enabled":true' || true)
[ "$enabled" -gt 0 ] && c=ok || c=off
check "job module enabled" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/registry" \
  -H "Content-Type: application/json;charset=UTF-8" \
  -d '{"registryGroup":"EXECUTOR","registryKey":"smoke-job-app","registryValue":"http://10.9.9.11:9999/"}')
check "executor /api/registry -> 200" 200 "$code"

retcode=$(curl -s -X POST "$BASE/api/registry" \
  -H "Content-Type: application/json;charset=UTF-8" \
  -d '{"registryGroup":"EXECUTOR","registryKey":"smoke-job-app","registryValue":"http://10.9.9.11:9999/"}' \
  | grep -c '"code":200' || true)
[ "$retcode" -gt 0 ] && c=ok || c=missing
check "registry response ReturnT code=200" ok "$c"

listed=$(curl -s "$BASE/admin/api/job/apps" | grep -c '"smoke-job-app"' || true)
[ "$listed" -gt 0 ] && c=ok || c=missing
check "job apps contains smoke-job-app" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/admin/api/job/trigger" \
  -H "Content-Type: application/json" \
  -d '{"appname":"no-such-job-app","executorHandler":"demoJobHandler"}')
check "trigger unknown app -> 400" 400 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/callback" \
  -H "Content-Type: application/json;charset=UTF-8" \
  -d '[{"logId":999999,"logDateTim":1700000000000,"handleCode":200,"handleMsg":"smoke"}]')
check "executor /api/callback -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/registryRemove" \
  -H "Content-Type: application/json;charset=UTF-8" \
  -d '{"registryGroup":"EXECUTOR","registryKey":"smoke-job-app","registryValue":"http://10.9.9.11:9999/"}')
check "executor /api/registryRemove -> 200" 200 "$code"

listed=$(curl -s "$BASE/admin/api/job/apps" | grep -c '"smoke-job-app"' || true)
[ "$listed" = 0 ] && c=ok || c=still-there
check "job apps no longer contains smoke-job-app" ok "$c"

# ---- ES module (devhelper ES on port 9200) ----
ES="${ES:-http://localhost:9200}"

code=$(curl -s -o /dev/null -w '%{http_code}' "$ES/")
check "GET / -> 200" 200 "$code"
version=$(curl -s "$ES/" | grep -c '"number":"5.6.1"' || true)
[ "$version" -gt 0 ] && c=ok || c=missing
check "info version 5.6.1" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$ES/smoke-es" \
  -H "Content-Type: application/json" -d '{"mappings":{"doc":{"properties":{"status":{"type":"keyword"}}}}}')
check "PUT /smoke-es -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$ES/smoke-es/doc/1?op_type=create" \
  -H "Content-Type: application/json" -d '{"status":"PAID","amount":10}')
check "index doc create -> 201" 201 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' -X PUT "$ES/smoke-es/doc/1?op_type=create" \
  -H "Content-Type: application/json" -d '{"status":"PAID","amount":10}')
check "index doc create conflict -> 409" 409 "$code"

found=$(curl -s "$ES/smoke-es/doc/1" | grep -c '"found":true' || true)
[ "$found" -gt 0 ] && c=ok || c=missing
check "get doc found" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' "$ES/smoke-es/doc/nope")
check "get missing doc -> 404" 404 "$code"

total=$(curl -s -X POST "$ES/smoke-es/_search" -H "Content-Type: application/json" \
  -d '{"query":{"term":{"status":"PAID"}}}' | grep -c '"total":1' || true)
[ "$total" -gt 0 ] && c=ok || c=missing
check "search term query total=1" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$ES/_bulk" \
  -H "Content-Type: application/x-ndjson" --data-binary \
  $'{"update":{"_index":"smoke-es","_type":"doc","_id":"1"}}\n{"doc":{"amount":99}}\n')
check "bulk update -> 200" 200 "$code"

amount=$(curl -s "$ES/smoke-es/doc/1" | grep -c '"amount":99' || true)
[ "$amount" -gt 0 ] && c=ok || c=missing
check "bulk updated amount=99" ok "$c"

code=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$ES/smoke-es")
check "DELETE /smoke-es -> 200" 200 "$code"

code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/admin/api/es/status")
check "admin es status -> 200" 200 "$code"

echo
echo "smoke: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
