using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Mvc.Testing;
using SettlementDesk.Bank;
using Xunit;

public sealed class StatementTests(WebApplicationFactory<Program> app) : IClassFixture<WebApplicationFactory<Program>>
{
    private const string Path = "/api/v1/bank-statements";
    private readonly HttpClient client = app.CreateClient();

    [Fact]
    public async Task ReturnsCompleteStatementWithNoMovements()
    {
        var statement = await client.GetFromJsonAsync<Statement>($"{Path}/DEMO-TRY-01/2026-12-02");
        Assert.NotNull(statement);
        Assert.True(statement.Complete);
        Assert.Equal(0, statement.EntryCount);
        Assert.Empty(statement.Entries);
    }

    [Fact]
    public async Task PreservesPayoutReferenceAndMinorUnits()
    {
        var statement = await client.GetFromJsonAsync<Statement>($"{Path}/DEMO-TRY-01/2026-12-03");
        Assert.NotNull(statement);
        Assert.Equal("DEMO-TRY-01", statement.AccountCode);
        Assert.Equal(new DateOnly(2026, 12, 3), statement.StatementDate);
        Assert.Equal("TRY", statement.Currency);
        Assert.Equal(1, statement.EntryCount);
        var row = Assert.Single(statement.Entries);
        Assert.Equal("HAKEDIS-20261202", row.PayoutReference);
        Assert.Equal("9475000", row.AmountMinor);
        Assert.Equal("CREDIT", row.Direction);
    }

    [Theory]
    [InlineData("DEMO-TRY-01/2026-12-01", HttpStatusCode.NotFound)]
    [InlineData("UNKNOWN/2026-12-03", HttpStatusCode.NotFound)]
    [InlineData("DEMO-TRY-01/20261203", HttpStatusCode.BadRequest)]
    public async Task DistinguishesUnknownStatementsFromMalformedDates(string request, HttpStatusCode expected)
    {
        using var response = await client.GetAsync($"{Path}/{request}");
        Assert.Equal(expected, response.StatusCode);
        Assert.Equal("application/problem+json", response.Content.Headers.ContentType?.MediaType);
    }

    [Fact]
    public async Task PublishesOpenApi32WithStatementSchema()
    {
        using var response = await client.GetAsync("/openapi/v1.json");
        response.EnsureSuccessStatusCode();
        using var document = JsonDocument.Parse(await response.Content.ReadAsStreamAsync());
        Assert.Equal("3.2.0", document.RootElement.GetProperty("openapi").GetString());
        var operations = document.RootElement.GetProperty("paths").GetProperty(Path + "/{accountCode}/{statementDate}");
        Assert.True(operations.GetProperty("get").GetProperty("responses").TryGetProperty("200", out _));
    }
}
