package com.xiaomitv.dtmb;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static com.xiaomitv.dtmb.UsageSeries.Entry;

public final class UsageSeriesTest {
    public static void main(String[] args) {
        check(UsageSeries.fraction(0, 0) == 0);
        check(UsageSeries.fraction(900_000_000L, 3_600_000_000L) == .25);
        check(Arrays.equals(UsageSeries.slots(List.of(), 0, 24), new long[24]));
        var hours = UsageSeries.slots(List.of(new Entry("0", 10), new Entry("23", 20)), 0, 24);
        check(hours.length == 24 && hours[0] == 10 && hours[23] == 20 && hours[1] == 0);
        var weekdays = UsageSeries.slots(List.of(new Entry("1", 50), new Entry("7", 30)), 1, 7);
        check(Arrays.equals(weekdays, new long[]{50, 0, 0, 0, 0, 0, 30}));

        LocalDate today = LocalDate.of(2028, 3, 1);
        var day = new Entry(today.toString(), 80);
        var single = UsageSeries.dates(List.of(day), 0, today, 0);
        check(single.first().equals(today) && Arrays.equals(single.values(), new long[]{80}));
        var week = UsageSeries.dates(List.of(day, new Entry("2028-02-28", 30)), 1, today, 7);
        check(week.first().equals(today.minusDays(6)));
        check(Arrays.equals(week.values(), new long[]{0, 0, 0, 0, 30, 0, 80}));
        var month = UsageSeries.dates(List.of(day), 0, today, 30);
        check(month.values().length == 30 && month.values()[29] == 80);

        var years = List.of(day, new Entry("2027-02-01", 10), new Entry("2025-12-25", 20));
        check(UsageSeries.dates(years, 0, today, 0).values()[29] == 80);
        check(UsageSeries.dates(years, 1, today, 0).values()[14] == 10);
        check(UsageSeries.dates(years, 2, today, 0).values()[0] == 20);
        System.out.println("Usage chart checks passed");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
}
