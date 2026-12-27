#!/usr/bin/env bash
# Run on Beget in the existing Academy Compose project. Only the app service changes.
set -euo pipefail
umask 077
stage=${1:?Expected the staged source directory}
[[ $stage =~ ^\.sources\.[A-Za-z0-9]+$ && -d $stage && ! -L $stage ]]
cleanup() {
    find "$stage" -depth -delete
}
trap cleanup EXIT
revision=$(cat "$stage/revision")
[[ $revision =~ ^[0-9a-f]{12}$ ]]
exec 8> .source-deploy.lock
flock -n 8
compose() { docker compose -p academy "$@"; }
fail() { echo "$1" >&2; exit 1; }

echo "Checking the active Academy deployment"
container=$(compose ps -q app)
[[ -n $container && $(docker inspect -f '{{.Name}}' "$container") == /academy-app-1 ]]
[[ $(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$container") == "$PWD" ]]
[[ -s backend/src/main/java/app/service/schedule/ScheduleService.java && -f backend/Dockerfile ]]
test -s "$stage/src/main/resources/portfolio/haarcascade_frontalface_default.xml"
previous=$(docker inspect -f '{{.Image}}' "$container")
target=$(docker inspect -f '{{.Config.Image}}' "$container")
[[ $(docker image inspect -f '{{.Id}}' "$target") == "$previous" ]] || fail "Running app image tag has drifted"
compose config --format json | python3 -c '
import json,sys,os
app=json.load(sys.stdin)["services"]["app"]
assert app["image"]==sys.argv[1] and os.path.samefile(app["build"]["context"],"backend"),"Unexpected app build context"
' "$target"
backup=$(mktemp -d "/opt/academy/backups/schedule-$revision.XXXXXXXX")
mkdir -p "$backup/old" "$stage/build"
printf '%s\n' "$previous" > "$backup/image"
cp -a backend/{Dockerfile,settings.gradle.kts,build.gradle.kts,src} "$stage/build/"
if [[ -f backend/.dockerignore ]]; then cp backend/.dockerignore "$stage/build/"; fi

# Keep host-only work. Apply only the Git delta and abort on overlapping edits.
echo "Merging source changes into a private build directory"
touch "$backup/changed"
while read -r path; do
    [[ $path =~ ^(build\.gradle\.kts|src/(main|test)/java/[A-Za-z0-9_/]+\.java|src/main/resources/portfolio/[A-Za-z0-9_]+\.xml)$ ]] || fail "Unexpected source path"
    file="$stage/build/$path"
    base="$stage/baseline/$path"
    next="$stage/$path"
    [[ ! -L $file && ! -L $next ]]
    cmp -s "$file" "$next" && continue
    if [[ -f $file ]]; then
        cmp -s "$base" "$next" && continue
        (cd backend && cp -p --parents "$path" "$backup/old/")
        if ! cmp -s "$base" "$file"; then
            [[ -f $base ]] || fail "Conflicting new file $path"
            echo "Merging host changes in $path"
            git merge-file "$file" "$base" "$next" || fail "Conflicting host changes in $path"
        else
            cp "$next" "$file"
        fi
    else
        install -D -m 644 "$next" "$file"
    fi
    echo "$path" >> "$backup/changed"
done < <(cd "$stage" && find src/main/java src/test/java src/main/resources/portfolio build.gradle.kts -type f)

# This private file never enters the source archive or Docker build context.
config=volumes/runtime/beget.properties
if [[ ! -e $config ]]; then
    [[ ! -L volumes && ! -L volumes/runtime && ! -L $config ]]
    mkdir -p volumes/runtime
    runuser -u schedule-codex -- head -c 4096 /home/schedule-codex/.config/my-academy/beget.properties |
        awk -F= '
          /^S3_(BUCKET|ACCESS_KEY|SECRET_KEY)=[a-zA-Z0-9._+\/-]+$/ && !seen[$1]++ { print; count++; next }
          { exit 1 }
          END { if (count != 3) exit 1 }
        ' > "$stage/beget.tmp"
    printf '%s\n' 'schedule.s3.enabled=true' >> "$stage/beget.tmp"
    install -m 600 "$stage/beget.tmp" "$config"
fi
[[ -f $config && ! -L $config && $(stat -c %a "$config") == 600 ]]
grep -qx 'schedule.s3.enabled=true' "$config"
override=compose.override.yaml
cat > "$stage/override" <<'YAML'
services:
  app:
    env_file:
      - ./volumes/runtime/beget.properties
    environment:
      SCHEDULE_S3_ENABLED: "true"
      SCHEDULE_S3_LOCAL: "false"
YAML
if [[ -e $override ]]; then
    cmp -s "$override" "$stage/override" || fail "Keep existing Compose override; configuration needs merging"
else
    [[ ! -e compose.override.yml && ! -L $override ]] || fail "Another Compose override is present"
    touch "$stage/add-override"
fi
compose -f compose.yaml -f "$stage/override" config --quiet

echo "Building and testing the backend on Beget before switching traffic"
candidate=academy-schedule:$revision
if ! BUILDKIT_PROGRESS=plain docker build -t "$candidate" "$stage/build" > "$backup/compile.log" 2>&1; then
    echo 'Build failed; live app unchanged'
    # Do not include application configuration, test output or environment values in public CI logs.
    grep -iE '(^ERROR|^FAILURE|^Step [0-9]+/|^failed|unknown flag|ERROR:|Execution failed|Could not |[.]java:[0-9]+:| FAILED$|failed to solve:|error response from daemon|no such file|permission denied|timed out|[.]Dockerfile|out of memory|exit code|no space left|not found|cannot |non-zero code|name resolution|connection refused|connection reset|x509:|fatal:|temporary failure|^ >|buildx)' "$backup/compile.log" |
        grep -Evi 'token|pass(word)?[=:]|secret|access.key|[.]properties[:=]|Authorization|^Step [0-9]+/[0-9]+ : (ARG|ENV)' |
        sed -E 's#https?://[^ ]+#<url>#g' | tail -18 | cut -c1-165 || :
    echo "Build log lines: $(wc -l < "$backup/compile.log")"
    exit 1
fi
# Validate S3 delivery to the image user before touching the live process.
docker run --name "academy-config-$revision" --rm --network none \
    --env-file "$config" -e SCHEDULE_S3_ENABLED=true -v "$PWD/$config:/app/$config:ro" \
    --entrypoint sh "$candidate" -ec '
      test "$SCHEDULE_S3_ENABLED" = true && test -n "$S3_ACCESS_KEY" && test -n "$S3_SECRET_KEY" && test -n "$S3_BUCKET" || exit 1
      if test -r ./volumes/runtime/beget.properties; then echo "Image can read the old mount"; else echo "Image user cannot read the old mount"; fi
      echo "Verified S3 environment in candidate"
    '
docker tag "$previous" "academy-schedule:before-$revision"
restart() {
    compose up -d --no-deps --no-build --pull never --force-recreate app > "$backup/restart.log" 2>&1
}
rollback() {
    echo "Restoring prior backend image and sources"
    docker tag "$previous" "$target"
    if [[ -f $stage/add-override ]] && cmp -s "$override" "$stage/override"; then unlink "$override"; fi
    while read -r path; do
        if [[ -f "$backup/old/$path" ]]; then
            cp -p "$backup/old/$path" "backend/$path"
        elif cmp -s "backend/$path" "$stage/build/$path"; then
            unlink "backend/$path"
        fi
    done < "$backup/changed"
    if [[ -f $stage/switched ]]; then restart; fi
}
trap 'rollback; cleanup' EXIT
if [[ -f $stage/add-override ]]; then install -m 600 "$stage/override" "$override"; fi
compose config --format json | python3 -c '
import json,sys
env=json.load(sys.stdin)["services"]["app"]["environment"]
assert env.get("SCHEDULE_S3_ENABLED")=="true" and env.get("SCHEDULE_S3_LOCAL")=="false"
assert all(env.get(k) for k in ("S3_BUCKET","S3_ACCESS_KEY","S3_SECRET_KEY"))
'
while read -r path; do
    install -D -m 644 "$stage/build/$path" "backend/$path"
done < "$backup/changed"
docker tag "$candidate" "$target"
touch "$stage/switched"
restart
container=$(compose ps -q app)
[[ $(docker inspect -f '{{.Image}}' "$container") == "$(docker image inspect -f '{{.Id}}' "$candidate")" ]]
docker exec "$container" sh -ec 'test "$SCHEDULE_S3_ENABLED" = true && test -n "$S3_BUCKET" && test -n "$S3_SECRET_KEY" && test -n "$S3_ACCESS_KEY"'
echo "Verified S3 environment in app"
for attempt in {1..60}; do
    if docker logs --tail 1500 "$container" 2>&1 | grep -E 'Loaded [1-9][0-9]* teacher profiles from S3' >/dev/null &&
       [[ $(curl -sS --max-time 6 -o /dev/null -w '%{http_code}' https://api.myimsit.ru/schedule/api/v1/teachers/search) == 403 ]]; then
        trap cleanup EXIT
        echo "Application online, S3 portfolios loaded"
        exit 0
    fi
    if docker logs --tail 500 "$container" 2>&1 | grep -F "S3 portfolio refresh failed" >/dev/null; then break; fi
    sleep 4
done
docker logs --tail 1500 "$container" 2>&1 | grep -Eo '([a-zA-Z0-9.]+Exception|[a-zA-Z0-9.]+Error|S3 portfolio refresh failed|Started App|APPLICATION FAILED TO START|S3 workbook listing failed)' | sort -u | head -12 || :
exit 1
