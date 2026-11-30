package com.sevadesk.contacts;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The CSV reader copes with what spreadsheets actually produce. */
class CsvTests {

    @Test
    void quotedCellsWithCommasQuotesAndLineBreaks() {
        var rows = Csv.parse("First name,Notes\r\nGovinda,\"Likes kirtan, \"\"loves\"\" prasadam\r\nsecond line\"\r\nRadha,\r\n");
        assertThat(rows).containsExactly(
                List.of("First name", "Notes"),
                List.of("Govinda", "Likes kirtan, \"loves\" prasadam\r\nsecond line"),
                List.of("Radha", ""));
    }

    @Test
    void emptyLinesAndRowsOfOnlyCommasAreDropped() {
        assertThat(Csv.parse("a,b\n\n,,\n1,2\n")).containsExactly(List.of("a", "b"), List.of("1", "2"));
    }

    @Test
    void excelSemicolonFilesAreRead() {
        assertThat(Csv.parse("First name;City\nJosé;Edison, NJ\n"))
                .containsExactly(List.of("First name", "City"), List.of("José", "Edison, NJ"));
    }

    @Test
    void utf8WithByteOrderMarkAndOldWindowsEncodingBothDecode() {
        byte[] bom = "﻿First name\nMādhava\n".getBytes(StandardCharsets.UTF_8);
        assertThat(Csv.decode(bom)).isEqualTo("First name\nMādhava\n");
        byte[] windows = {'J', 'o', 's', (byte) 0xE9};           // "José" saved by older Excel
        assertThat(Csv.decode(windows)).isEqualTo("José");
    }

    @Test
    void templateHeaderRoundTrips() {
        var header = Csv.parse(Csv.decode(ContactImport.template().getBytes(StandardCharsets.UTF_8))).getFirst();
        assertThat(header.getFirst()).isEqualTo("First name *");
        assertThat(header).hasSize(ContactImport.Column.values().length);
        assertThat(header.stream().map(ContactImport.Column::byHeader)).doesNotContainNull();
    }

    @Test
    void writtenCellsAreQuotedOnlyWhenNeeded() {
        assertThat(Csv.line(List.of("a", "b,c", "say \"hi\""))).isEqualTo("a,\"b,c\",\"say \"\"hi\"\"\"\r\n");
    }
}
