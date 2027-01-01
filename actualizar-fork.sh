#!/usr/bin/env bash
# Trae lo último de Forge al fork: comprueba que encaja, compila la APK en GitHub y da el enlace.
# Uso: ./actualizar-fork.sh [--forzar]   (--forzar compila aunque no haya novedades)
set -euo pipefail
cd "$(dirname "$0")"

REPO=SorinJavaMast3r/forge-adventure-commander
RAMA=adventure-commander
FLUJO=fork-apk.yml

gh auth status >/dev/null 2>&1 || { echo "No has iniciado sesión en GitHub. Ejecuta: gh auth login"; exit 1; }

echo "Buscando novedades..."
git fetch --quiet --no-tags https://github.com/Card-Forge/forge.git master
FORGE=$(git rev-parse FETCH_HEAD)
git fetch --quiet --no-tags "https://github.com/$REPO.git" "$RAMA"
FORK=$(git rev-parse FETCH_HEAD)

if [ -n "$(git status --porcelain)" ] || [ -n "$(git rev-list "$FORK..$RAMA")" ]; then
    echo "Aviso: tienes cambios en este ordenador sin subir. No entrarán en la APK."
fi

NOTAS=$(gh release view --repo "$REPO" --json body --jq .body 2>/dev/null || true)
if [ "${1:-}" != --forzar ] && [[ $NOTAS == *"$FORGE"* && $NOTAS == *"$FORK"* ]]; then
    echo "Ya está todo al día: la última APK incluye lo último de Forge."
    exit 0
fi

ANTERIOR=$(grep -oP 'Card-Forge/forge/commit/\K[0-9a-f]{40}' <<< "$NOTAS" || true)
if [ -n "$ANTERIOR" ] && git cat-file -e "$ANTERIOR" 2>/dev/null; then
    echo "Cambios nuevos de Forge: $(git rev-list --count --no-merges "$ANTERIOR..$FORGE")"
    git --no-pager log --no-merges --format='  - %s' -n 15 "$ANTERIOR..$FORGE"
fi

# Prueba la mezcla sin tocar tus archivos.
if ! RESULTADO=$(git merge-tree --write-tree --name-only --no-messages "$FORK" "$FORGE"); then
    echo "Forge ha cambiado lo mismo que nosotros en estos archivos:"
    tail -n +2 <<< "$RESULTADO" | sed 's/^/  - /'
    echo "Hay que arreglarlo a mano antes de actualizar. Tu app sigue funcionando como está."
    exit 1
fi

echo "Encaja bien. Compilando en GitHub (unos 5 minutos)..."
ULTIMA=$(gh run list --repo "$REPO" --workflow "$FLUJO" --limit 1 --json databaseId --jq '.[0].databaseId // 0')
gh workflow run "$FLUJO" --repo "$REPO" --ref "$RAMA" >/dev/null
ID=$ULTIMA
for _ in $(seq 30); do
    sleep 2
    ID=$(gh run list --repo "$REPO" --workflow "$FLUJO" --limit 1 --json databaseId --jq '.[0].databaseId // 0')
    [ "$ID" != "$ULTIMA" ] && break
done
[ "$ID" != "$ULTIMA" ] || { echo "GitHub no ha empezado la compilación. Mira https://github.com/$REPO/actions"; exit 1; }

if gh run watch "$ID" --repo "$REPO" --interval 15 --exit-status >/dev/null; then
    echo "Lista. Abre la app en el móvil y acepta la actualización, o descárgala aquí:"
    echo "https://github.com/$REPO/releases/latest"
else
    echo "La compilación ha fallado: https://github.com/$REPO/actions/runs/$ID"
    exit 1
fi
