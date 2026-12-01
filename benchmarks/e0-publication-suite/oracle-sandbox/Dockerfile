FROM eclipse-temurin:21-jdk-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends maven \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /opt/evo-oracle /work \
    && groupadd -g 65532 nonroot \
    && useradd -u 65532 -g 65532 -d /work -s /usr/sbin/nologin nonroot \
    && chown -R 65532:65532 /opt/evo-oracle /work

COPY run-slice.sh /opt/evo-oracle/run-slice.sh
RUN chmod 0755 /opt/evo-oracle/run-slice.sh

USER 65532:65532
WORKDIR /work

ENTRYPOINT ["/opt/evo-oracle/run-slice.sh"]
CMD ["/input", "/output"]
