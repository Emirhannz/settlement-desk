FROM mcr.microsoft.com/dotnet/sdk:11.0 AS build
WORKDIR /src
COPY global.json ./
COPY SettlementDesk.Bank/SettlementDesk.Bank.csproj SettlementDesk.Bank/
RUN dotnet restore SettlementDesk.Bank/SettlementDesk.Bank.csproj
COPY SettlementDesk.Bank/ SettlementDesk.Bank/
RUN dotnet publish SettlementDesk.Bank/SettlementDesk.Bank.csproj --no-restore -c Release -o /out

FROM mcr.microsoft.com/dotnet/aspnet:11.0
WORKDIR /app
COPY --from=build /out .
ENV ASPNETCORE_URLS=http://0.0.0.0:5080
EXPOSE 5080
USER $APP_UID
ENTRYPOINT ["dotnet", "SettlementDesk.Bank.dll"]
