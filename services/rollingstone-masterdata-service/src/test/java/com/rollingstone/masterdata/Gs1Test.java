package com.rollingstone.masterdata;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.rollingstone.masterdata.domain.Gs1;
import com.rollingstone.masterdata.domain.MasterDataTypes.BarcodeType;
import com.rollingstone.masterdata.domain.MasterDataTypes.IdentifierScheme;

/**
 * GS1 check digits and identifier formats, without a database (WMS §04 "Product master", "Business partners").
 */
class Gs1Test {

    @Test
    void publishedExamplesHaveValidCheckDigits() {
        assertThat(Gs1.validCheckDigit("4006381333931")).as("EAN-13").isTrue();
        assertThat(Gs1.validCheckDigit("036000291452")).as("UPC-A").isTrue();
        assertThat(Gs1.validCheckDigit("96385074")).as("EAN-8").isTrue();
        assertThat(Gs1.validCheckDigit("4006381333932")).isFalse();
        assertThat(Gs1.validCheckDigit("40063813339x1")).isFalse();
        assertThat(Gs1.checkDigit("1061414100001")).isEqualTo(9);
    }

    @Test
    void barcodesAndIdentifiersHaveTheirFormats() {
        assertThat(BarcodeType.GTIN.accepts("10614141000019")).as("GTIN-14").isTrue();
        assertThat(BarcodeType.GTIN.accepts("1234567")).as("no GTIN-7").isFalse();
        assertThat(BarcodeType.GTIN.accepts("4006381333932")).isFalse();
        assertThat(BarcodeType.OTHER.accepts("LPN-0001")).isTrue();
        assertThat(IdentifierScheme.GLN.accepts("4006381333931")).isTrue();
        assertThat(IdentifierScheme.GLN.accepts("4006381333932")).isFalse();
        assertThat(IdentifierScheme.DUNS.accepts("123456789")).isTrue();
        assertThat(IdentifierScheme.DUNS.accepts("12345678")).isFalse();
        assertThat(IdentifierScheme.SCAC.accepts("ABCD")).isTrue();
        assertThat(IdentifierScheme.SCAC.accepts("abcd")).isFalse();
        assertThat(IdentifierScheme.EDI.accepts("ZZ:ACME SUPPLY")).isTrue();
        assertThat(IdentifierScheme.EDI.accepts("ACME")).isFalse();
    }
}
