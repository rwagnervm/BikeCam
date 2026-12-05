#!/bin/sh
# Roda o programa com o usuário do computador, e não como root, para os arquivos em /saida e /dados
# ficarem dele. O usuário é, nesta ordem: PUID/PGID, o dono de /saida ou o dono de /videos.
# No Docker do Windows tudo aparece como root, e o programa segue como root.
set -e
if [ "$(id -u)" = 0 ]; then
    uid=${PUID:-}
    gid=${PGID:-}
    for dir in /saida /videos; do
        [ -z "$uid" ] && [ -d "$dir" ] && [ "$(stat -c %u "$dir")" != 0 ] && uid=$(stat -c %u "$dir") && gid=${gid:-$(stat -c %g "$dir")}
    done
    if [ -n "$uid" ] && [ "$uid" != 0 ]; then
        gid=${gid:-$uid}
        # Pastas que o Docker criou, ou que sobraram de quando o programa rodava como root.
        [ -d /saida ] && [ "$(stat -c %u /saida)" = 0 ] && chown "$uid:$gid" /saida || true
        [ -d /dados ] && find /dados -user 0 -exec chown -h "$uid:$gid" {} + || true
        # Grupos donos dos dispositivos da GPU (render, video): o número muda de um computador para outro.
        groups=$gid
        for dev in /dev/dri/*; do
            [ -c "$dev" ] && groups="$groups,$(stat -c %g "$dev")"
        done
        # O usuário não existe dentro da imagem; o Java e o Skia precisam de uma pasta pessoal gravável.
        export HOME=/tmp OVERLAY_PC_OPTS="-Duser.home=/tmp ${OVERLAY_PC_OPTS:-}"
        exec setpriv --reuid="$uid" --regid="$gid" --groups="$groups" overlay-pc "$@"
    fi
fi
exec overlay-pc "$@"
