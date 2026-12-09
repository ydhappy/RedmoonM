# 매니저 콘솔 이미지 (문서 검증용 — 이 저장소에서는 docker 실행을 확인하지 않았다)
FROM mcr.microsoft.com/dotnet/sdk:8.0 AS build
WORKDIR /src
COPY Eldarn.sln Directory.Build.props ./
COPY src/Eldarn.Protocol/Eldarn.Protocol.csproj src/Eldarn.Protocol/
COPY src/Eldarn.Persistence/Eldarn.Persistence.csproj src/Eldarn.Persistence/
COPY src/Eldarn.Server/Eldarn.Server.csproj src/Eldarn.Server/
COPY src/Eldarn.Host/Eldarn.Host.csproj src/Eldarn.Host/
COPY src/Eldarn.Manager/Eldarn.Manager.csproj src/Eldarn.Manager/
COPY tools/Eldarn.ClientSim/Eldarn.ClientSim.csproj tools/Eldarn.ClientSim/
COPY tests/Eldarn.Tests/Eldarn.Tests.csproj tests/Eldarn.Tests/
RUN dotnet restore src/Eldarn.Manager/Eldarn.Manager.csproj
COPY . .
RUN dotnet publish src/Eldarn.Manager/Eldarn.Manager.csproj -c Release -o /app --no-restore

FROM mcr.microsoft.com/dotnet/aspnet:8.0 AS runtime
WORKDIR /app
COPY --from=build /app .
ENV ASPNETCORE_URLS=http://0.0.0.0:8080 \
    Game__DatabasePath=/data/eldarn.db \
    Game__HostBaseUrl=http://game:5556 \
    Manager__BackupDirectory=/data/backups
RUN mkdir -p /data/backups
EXPOSE 8080
ENTRYPOINT ["dotnet", "Eldarn.Manager.dll"]
