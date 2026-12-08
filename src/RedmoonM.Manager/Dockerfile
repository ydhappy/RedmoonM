# 매니저 콘솔 이미지 (문서 검증용 — 이 저장소에서는 docker 실행을 확인하지 않았다)
FROM mcr.microsoft.com/dotnet/sdk:8.0 AS build
WORKDIR /src
COPY RedmoonM.sln Directory.Build.props ./
COPY src/RedmoonM.Protocol/RedmoonM.Protocol.csproj src/RedmoonM.Protocol/
COPY src/RedmoonM.Persistence/RedmoonM.Persistence.csproj src/RedmoonM.Persistence/
COPY src/RedmoonM.Server/RedmoonM.Server.csproj src/RedmoonM.Server/
COPY src/RedmoonM.Host/RedmoonM.Host.csproj src/RedmoonM.Host/
COPY src/RedmoonM.Manager/RedmoonM.Manager.csproj src/RedmoonM.Manager/
COPY tools/RedmoonM.ClientSim/RedmoonM.ClientSim.csproj tools/RedmoonM.ClientSim/
COPY tests/RedmoonM.Tests/RedmoonM.Tests.csproj tests/RedmoonM.Tests/
RUN dotnet restore src/RedmoonM.Manager/RedmoonM.Manager.csproj
COPY . .
RUN dotnet publish src/RedmoonM.Manager/RedmoonM.Manager.csproj -c Release -o /app --no-restore

FROM mcr.microsoft.com/dotnet/aspnet:8.0 AS runtime
WORKDIR /app
COPY --from=build /app .
ENV ASPNETCORE_URLS=http://0.0.0.0:8080 \
    Game__DatabasePath=/data/redmoon.db \
    Game__HostBaseUrl=http://game:5556 \
    Manager__BackupDirectory=/data/backups
RUN mkdir -p /data/backups
EXPOSE 8080
ENTRYPOINT ["dotnet", "RedmoonM.Manager.dll"]
