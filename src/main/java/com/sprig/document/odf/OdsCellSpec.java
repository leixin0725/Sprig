package com.sprig.document.odf;

/** ODS 待写入单元格的值规格：空、文本、数字、布尔或 OpenFormula 公式（不预置缓存）。 */
record OdsCellSpec(Kind kind, String display, String numeric, String booleanValue, String formula) {

    enum Kind { EMPTY, TEXT, NUMBER, BOOLEAN, FORMULA }

    static OdsCellSpec blank() {
        return new OdsCellSpec(Kind.EMPTY, "", null, null, null);
    }

    static OdsCellSpec text(String display) {
        if (display == null || display.isEmpty()) {
            return blank();
        }
        return new OdsCellSpec(Kind.TEXT, display, null, null, null);
    }

    static OdsCellSpec number(String display, String numeric) {
        return new OdsCellSpec(Kind.NUMBER, display, numeric, null, null);
    }

    static OdsCellSpec bool(boolean value) {
        return new OdsCellSpec(Kind.BOOLEAN, value ? "TRUE" : "FALSE", null, value ? "true" : "false", null);
    }

    static OdsCellSpec formula(String openFormula) {
        return new OdsCellSpec(Kind.FORMULA, "", null, null, openFormula);
    }

    boolean empty() {
        return kind == Kind.EMPTY;
    }
}
