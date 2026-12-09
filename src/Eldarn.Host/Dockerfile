# 게임 서버 이미지 (문서 검증용 — 이 저장소에서는 docker 실행을 확인하지 않았다)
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
RUN dotnet restore src/Eldarn.Host/Eldarn.Host.csproj
COPY . .
RUN dotnet publish src/Eldarn.Host/Eldarn.Host.csproj -c Release -o /app --no-restore

FROM mcr.microsoft.com/dotnet/aspnet:8.0 AS runtime
WORKDIR /app
COPY --from=build /app .
ENV ASPNETCORE_URLS=http://0.0.0.0:5556 \
    Game__DatabasePath=/data/eldarn.db \
    Game__BindAddress=0.0.0.0 \
    Game__Port=5555
RUN mkdir -p /data
EXPOSE 5555 5556
ENTRYPOINT ["dotnet", "Eldarn.Host.dll"]
