#!/usr/bin/env bash
# Run inside the existing, bind-mounted Compose project. The image starts Gradle bootRun.
set -euo pipefail
umask 077
stage=${1:?Expected the staged source directory}
[[ $stage =~ ^\.sources\.[A-Za-z0-9]+$ && -d $stage && ! -L $stage ]]
cleanup() {
    # Only this invocation's private mktemp directory, never the project or its volumes.
    find "$stage" -depth -delete
}
trap cleanup EXIT
test -s "$stage/previous.tree"
test -s "$stage/src/main/resources/portfolio/haarcascade_frontalface_default.xml"
echo "Checking Compose service and mount"
test -f settings.gradle.kts
test -f src/main/resources/application.properties
docker compose config --quiet 2>/dev/null || { echo "Invalid service configuration"; exit 1; }
container=$(docker compose ps -q app)
test -n "$container" || { echo "Compose did not identify the running app"; exit 1; }
mount=$(docker inspect -f '{{range .Mounts}}{{if eq .Destination "/service/schedule-parse-service"}}{{.Source}}{{end}}{{end}}' "$container")
test "$mount" = "$PWD" || { echo "Wrong bind mount"; exit 1; }
docker inspect -f '{{json .Config.Cmd}}' "$container" | grep 'bootRun' >/dev/null || { echo "Running app does not use bootRun"; exit 1; }
exec 8> .source-deploy.lock
flock -n 8

# The private credentials are provisioned on Beget. Never interpret them as shell input.
config=volumes/runtime/beget.properties
backup=$(mktemp -d "$HOME/schedule-backup.XXXXXXXX")
if [[ ! -e $config ]]; then
    echo "Checking first-time Beget configuration"
    [[ ! -L volumes && ! -L volumes/runtime && ! -L $config ]]
    install -d -m 700 volumes/runtime
    runuser -u schedule-codex -- head -c 4096 /home/schedule-codex/.config/my-academy/beget.properties |
        awk -F= '
          /^S3_(BUCKET|ACCESS_KEY|SECRET_KEY)=[a-zA-Z0-9._+\/-]+$/ && !seen[$1]++ { print; count++; next }
          { exit 1 }
          END { if (count != 3) exit 1 }
        ' > "$backup/beget.tmp"
    printf '%s\n' 'schedule.s3.enabled=true' >> "$backup/beget.tmp"
    install -m 600 "$backup/beget.tmp" "$config"
    unlink "$backup/beget.tmp"
fi
[[ -f $config && ! -L $config && $(stat -c %a "$config") == 600 ]]
grep -qx 'schedule.s3.enabled=true' "$config"

# Preserve host-only Java fixes, and stop on conflicts with files changed in this release.
echo "Checking source differences"
mkdir -p "$backup/old"
cp settings.gradle.kts "$stage/"
while read -r path; do
    [[ $path =~ ^(build\.gradle\.kts|src/main/java/[A-Za-z0-9_/]+\.java|src/main/resources/portfolio/[A-Za-z0-9_]+\.xml)$ && ! -L $path ]]
    if [[ -f $path ]]; then
        cmp -s "$path" "$stage/$path" && continue
        previous=$(awk -v path="$path" '$4==path {print $3}' "$stage/previous.tree")
        if [[ -n $previous && $(git hash-object "$stage/$path") == "$previous" ]]; then
            cp "$path" "$stage/$path"
            continue
        fi
        if [[ -z $previous || $(git hash-object "$path") != "$previous" ]]; then
            echo "Conflicting server file: $path"
            exit 1
        fi
        cp --parents "$path" "$backup/old/"
    fi
    echo "$path" >> "$backup/changed"
done < <(cd "$stage" && find src/main/java src/main/resources/portfolio build.gradle.kts -type f)
touch "$backup/changed"

# Resolve dependencies and compile before interrupting traffic.
echo "Compiling incoming sources"
cat > "$stage/resolve.gradle" <<'GRADLE'
allprojects { afterEvaluate {
    tasks.register('resolveBackendRuntime') { doLast { configurations.runtimeClasspath.resolve() } }
} }
GRADLE
if ! docker exec -w "/service/schedule-parse-service/$stage" "$container" \
    gradle --no-daemon --max-workers=2 -I resolve.gradle classes resolveBackendRuntime > "$backup/compile.log" 2>&1; then
    echo 'Compilation failed, live sources unchanged'
    grep -E '^(FAILURE|Execution failed for task|> Could not resolve [a-zA-Z0-9.-]+:|[^ ]+\.java:[0-9]+: error:|.*Gradle build daemon disappeared)' "$backup/compile.log" | head -8 | cut -c1-160 || :
    exit 1
fi

rollback() {
    echo 'Restoring previous application sources'
    while read -r path; do
        if [[ -f "$backup/old/$path" ]]; then
            cp "$backup/old/$path" "$path"
        elif [[ -f $path ]] && cmp -s "$path" "$stage/$path"; then
            unlink "$path"
        fi
    done < "$backup/changed"
    docker compose restart app
}
trap 'rollback; cleanup' EXIT
while read -r path; do
    install -D -m 644 "$stage/$path" "$path"
done < "$backup/changed"
docker compose restart app
since=$(docker inspect -f '{{.State.StartedAt}}' "$container")
for attempt in {1..60}; do
    if docker logs --since "$since" --tail 500 "$container" 2>&1 | grep -E 'Loaded [1-9][0-9]* teacher profiles from S3' >/dev/null &&
       [[ $(curl -sS --max-time 6 -o /dev/null -w '%{http_code}' https://api.myimsit.ru/schedule/api/v1/teachers/search) == 403 ]]; then
        trap cleanup EXIT
        echo 'Application online, S3 portfolios loaded'
        exit 0
    fi
    sleep 4
done
exit 1
