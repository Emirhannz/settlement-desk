using System.Globalization;
using Microsoft.AspNetCore.Mvc;

namespace SettlementDesk.Bank;

[ApiController]
[Route("api/v1/bank-statements")]
public sealed class StatementsController(IConfiguration configuration) : ControllerBase
{
    private const string DemoAccount = "DEMO-TRY-01";

    private static readonly IReadOnlyDictionary<DateOnly, Entry[]> Catalog = new Dictionary<DateOnly, Entry[]>
    {
        [new(2026, 12, 2)] = [],
        [new(2026, 12, 3)] = [new("BANK-1203-01", "HAKEDIS-20261202", new(2026, 12, 3), "CREDIT", "9475000", "TRY")],
        [new(2026, 12, 4)] = [new("BANK-1204-01", "HAKEDIS-20261203", new(2026, 12, 4), "CREDIT", "75000", "TRY")]
    };

    [HttpGet("{accountCode}/{statementDate}")]
    [ProducesResponseType<Statement>(StatusCodes.Status200OK)]
    [ProducesResponseType<ProblemDetails>(StatusCodes.Status400BadRequest)]
    [ProducesResponseType<ProblemDetails>(StatusCodes.Status404NotFound)]
    public async Task<ActionResult<Statement>> Get(string accountCode, string statementDate, CancellationToken cancellationToken)
    {
        if (!DateOnly.TryParseExact(statementDate, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date))
            return Problem(statusCode: StatusCodes.Status400BadRequest, title: "Statement date must be yyyy-MM-dd.");

        if (accountCode != DemoAccount || !Catalog.TryGetValue(date, out var entries))
            return Problem(statusCode: StatusCodes.Status404NotFound, title: "Bank statement not found.");

        int latency = Math.Clamp(configuration.GetValue<int>("BankDemo:ResponseDelayMs"), 0, 10_000);
        if (latency > 0)
            await Task.Delay(latency, cancellationToken);

        return new Statement(DemoAccount, date, "TRY", true, entries.Length, entries);
    }
}

public sealed record Statement(string AccountCode, DateOnly StatementDate, string Currency, bool Complete,
    int EntryCount, IReadOnlyList<Entry> Entries);
public sealed record Entry(string EntryId, string? PayoutReference, DateOnly BookedDate, string Direction,
    string AmountMinor, string Currency);
