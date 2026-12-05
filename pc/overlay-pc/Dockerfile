# BikeCam Overlay PC: Java 21 + jellyfin-ffmpeg (NVENC, QSV, VA-API com os drivers da Intel e os
# filtros overlay_cuda/overlay_vaapi, que misturam o HUD na GPU).
#
# O programa é compilado fora da imagem (a build do repositório inclui os apps Android e precisaria
# do SDK do Android):
#   ./gradlew :pc:overlay-pc:installDist
#   docker build -t bikecam-overlay-pc pc/overlay-pc
FROM eclipse-temurin:21-jre-noble

ARG JELLYFIN_FFMPEG=8.1.3-2
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl libfontconfig1 libgl1 \
    && curl -fsSL -o /tmp/jellyfin-ffmpeg.deb \
        "https://github.com/jellyfin/jellyfin-ffmpeg/releases/download/v${JELLYFIN_FFMPEG}/jellyfin-ffmpeg8_${JELLYFIN_FFMPEG}-noble_amd64.deb" \
    && apt-get install -y --no-install-recommends /tmp/jellyfin-ffmpeg.deb \
    && rm -f /tmp/jellyfin-ffmpeg.deb \
    && apt-get purge -y curl && apt-get autoremove -y && rm -rf /var/lib/apt/lists/*

ENV FFMPEG=/usr/lib/jellyfin-ffmpeg/ffmpeg \
    FFPROBE=/usr/lib/jellyfin-ffmpeg/ffprobe \
    OVERLAY_DATA=/dados \
    OVERLAY_HOST=0.0.0.0 \
    NVIDIA_DRIVER_CAPABILITIES=compute,video,utility

COPY build/install/overlay-pc /opt/overlay-pc
RUN ln -s /opt/overlay-pc/bin/overlay-pc /usr/local/bin/overlay-pc
COPY --chmod=755 docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh

# /videos: entrada (vídeos e trilhas); /saida: vídeos prontos; /dados: cache dos mapas e ajustes.
VOLUME ["/videos", "/saida", "/dados"]
WORKDIR /saida
EXPOSE 8080
ENTRYPOINT ["docker-entrypoint.sh"]
# A página: http://localhost:8080 (o compose publica a porta só para este computador).
CMD ["serve"]
