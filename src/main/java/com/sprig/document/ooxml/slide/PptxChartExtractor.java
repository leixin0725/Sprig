package com.sprig.document.ooxml.slide;

import org.apache.poi.xddf.usermodel.chart.XDDFArea3DChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFAreaChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFBar3DChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFBubbleChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFDoughnutChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFLine3DChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFLineChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFNumericalDataSource;
import org.apache.poi.xddf.usermodel.chart.XDDFPie3DChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFPieChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFRadarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFScatterChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFSurface3DChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFSurfaceChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFTitle;
import org.apache.poi.xddf.usermodel.text.XDDFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTSerTx;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTStrData;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTStrRef;
import org.openxmlformats.schemas.drawingml.x2006.chart.CTStrVal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 XSLFChart 的缓存/字面量数据源提取标题、系列名、类别与数值。
 * 仅读取图表 XML 与内嵌缓存，不访问外部工作簿；系列名需按 POI 5.5.1 的各 Series 子类取 CTSerTx，
 * 因为公共基类 XDDFChartData.Series 未暴露标题读取方法（实测 5.5.1）。缺少缓存时记录到 missing，不猜测数值。
 */
final class PptxChartExtractor {

    private static final int MAX_POINTS_PER_SERIES = 500;

    record ChartData(String title, List<Series> series, List<String> missing) {
    }

    record Series(String name, boolean nameMissing, List<String> categories, List<String> values) {
    }

    private PptxChartExtractor() {
    }

    static ChartData extract(XSLFChart chart, int chartOrdinal) {
        List<String> missing = new ArrayList<>();
        String title = titleOf(chart);
        List<Series> seriesList = new ArrayList<>();
        List<XDDFChartData> dataList = chartSeries(chart, chartOrdinal, missing);
        int seriesNo = 0;
        for (XDDFChartData data : dataList) {
            int count;
            try {
                count = data.getSeriesCount();
            } catch (RuntimeException ex) {
                missing.add("图表 " + chartOrdinal + " 的系列列表无法解析: " + message(ex));
                continue;
            }
            for (int i = 0; i < count; i++) {
                seriesNo++;
                seriesList.add(readSeries(data, i, chartOrdinal, seriesNo, missing));
            }
        }
        if (seriesNo == 0) {
            missing.add("图表 " + chartOrdinal + " 没有可读的系列数据（可能为不支持的图表类型，或仅引用外部工作簿缓存）");
        }
        return new ChartData(title, seriesList, missing);
    }

    private static List<XDDFChartData> chartSeries(XSLFChart chart, int chartOrdinal, List<String> missing) {
        try {
            List<XDDFChartData> data = chart.getChartSeries();
            return data == null ? List.of() : data;
        } catch (RuntimeException ex) {
            missing.add("图表 " + chartOrdinal + " 的系列数据无法解析: " + message(ex));
            return List.of();
        }
    }

    private static Series readSeries(XDDFChartData data, int index, int chartOrdinal, int seriesNo,
                                     List<String> missing) {
        String name = "";
        boolean nameMissing = false;
        try {
            XDDFChartData.Series series = data.getSeries(index);
            if (series == null) {
                missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 为空，无法读取");
                return new Series("", true, List.of(), List.of());
            }
            name = seriesName(series);
            nameMissing = name == null || name.isBlank();
            name = name == null ? "" : name.trim();
            if (nameMissing) {
                missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 的名称无法从缓存读取（可能仅引用外部工作簿）");
            }
            XDDFDataSource<?> categories = series.getCategoryData();
            XDDFNumericalDataSource<? extends Number> values = series.getValuesData();
            return readPoints(categories, values, name, nameMissing, chartOrdinal, seriesNo, missing);
        } catch (RuntimeException ex) {
            missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 读取失败: " + message(ex));
            return new Series(name, nameMissing, List.of(), List.of());
        }
    }

    private static Series readPoints(XDDFDataSource<?> categories, XDDFNumericalDataSource<? extends Number> values,
                                     String name, boolean nameMissing, int chartOrdinal, int seriesNo,
                                     List<String> missing) {
        if (categories == null && values == null) {
            missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 的类别与数值缓存均不可用（可能仅引用外部工作簿）");
            return new Series(name, nameMissing, List.of(), List.of());
        }
        int categoryCount = pointCount(categories);
        int valueCount = pointCount(values);
        if (categories == null) {
            missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 的类别缓存不可用，仅返回数值");
        }
        if (values == null) {
            missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 的数值缓存不可用，仅返回类别");
        }
        if (categories != null && values != null && categoryCount != valueCount) {
            missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 的类别数（" + categoryCount
                    + "）与数值数（" + valueCount + "）不一致");
        }
        int total = Math.max(categoryCount, valueCount);
        if (total > MAX_POINTS_PER_SERIES) {
            missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 数据点过多（" + total
                    + "），仅返回前 " + MAX_POINTS_PER_SERIES + " 个");
        }
        int limit = Math.min(total, MAX_POINTS_PER_SERIES);
        List<String> categoryValues = new ArrayList<>();
        List<String> numericValues = new ArrayList<>();
        for (int point = 0; point < limit; point++) {
            if (point < categoryCount) {
                try {
                    categoryValues.add(text(categories.getPointAt(point)));
                } catch (RuntimeException ex) {
                    categoryValues.add("");
                    missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 第 " + (point + 1)
                            + " 个类别读取失败: " + message(ex));
                }
            }
            if (point < valueCount) {
                try {
                    Number number = values.getPointAt(point);
                    numericValues.add(number == null ? "" : formatNumber(number));
                } catch (RuntimeException ex) {
                    numericValues.add("");
                    missing.add("图表 " + chartOrdinal + " 系列 " + seriesNo + " 第 " + (point + 1)
                            + " 个数值读取失败: " + message(ex));
                }
            }
        }
        return new Series(name, nameMissing, List.copyOf(categoryValues), List.copyOf(numericValues));
    }

    private static int pointCount(XDDFDataSource<?> source) {
        if (source == null) {
            return 0;
        }
        try {
            return Math.max(0, source.getPointCount());
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Number number) {
            return formatNumber(number);
        }
        return String.valueOf(value).trim();
    }

    private static String titleOf(XSLFChart chart) {
        try {
            if (!chart.getCTChart().isSetTitle()) {
                return "";
            }
            XDDFTitle title = chart.getTitle();
            if (title != null && title.getBody() != null) {
                StringBuilder builder = new StringBuilder();
                for (XDDFTextParagraph paragraph : title.getBody().getParagraphs()) {
                    if (builder.length() > 0) {
                        builder.append('\n');
                    }
                    String text = paragraph.getText();
                    builder.append(text == null ? "" : text);
                }
                String text = builder.toString().trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
            String shapeText = chart.getTitleShape() == null ? "" : chart.getTitleShape().getText();
            return shapeText == null ? "" : shapeText.trim();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static String seriesName(XDDFChartData.Series series) {
        CTSerTx tx = seriesText(series);
        if (tx == null) {
            return "";
        }
        if (tx.isSetV() && tx.getV() != null) {
            return tx.getV();
        }
        if (tx.isSetStrRef()) {
            CTStrRef reference = tx.getStrRef();
            if (reference != null && reference.isSetStrCache() && reference.getStrCache() != null) {
                StringBuilder builder = new StringBuilder();
                CTStrData cache = reference.getStrCache();
                for (int i = 0; i < cache.sizeOfPtArray(); i++) {
                    CTStrVal point = cache.getPtArray(i);
                    if (point != null && point.getV() != null) {
                        builder.append(point.getV());
                    }
                }
                return builder.toString();
            }
        }
        return "";
    }

    private static CTSerTx seriesText(XDDFChartData.Series series) {
        if (series instanceof XDDFBarChartData.Series value) return value.getCTBarSer().getTx();
        if (series instanceof XDDFBar3DChartData.Series value) return value.getCTBarSer().getTx();
        if (series instanceof XDDFLineChartData.Series value) return value.getCTLineSer().getTx();
        if (series instanceof XDDFLine3DChartData.Series value) return value.getCTLineSer().getTx();
        if (series instanceof XDDFPieChartData.Series value) return value.getCTPieSer().getTx();
        if (series instanceof XDDFPie3DChartData.Series value) return value.getCTPieSer().getTx();
        if (series instanceof XDDFDoughnutChartData.Series value) return value.getCTPieSer().getTx();
        if (series instanceof XDDFAreaChartData.Series value) return value.getCTAreaSer().getTx();
        if (series instanceof XDDFArea3DChartData.Series value) return value.getCTAreaSer().getTx();
        if (series instanceof XDDFScatterChartData.Series value) return value.getCTScatterSer().getTx();
        if (series instanceof XDDFRadarChartData.Series value) return value.getCTRadarSer().getTx();
        if (series instanceof XDDFBubbleChartData.Series value) return value.getCTBubbleSer().getTx();
        if (series instanceof XDDFSurfaceChartData.Series value) return value.getCTSurfaceSer().getTx();
        if (series instanceof XDDFSurface3DChartData.Series value) return value.getCTSurfaceSer().getTx();
        return null;
    }

    static String formatNumber(Number number) {
        if (number == null) {
            return "";
        }
        if (number instanceof Double || number instanceof Float) {
            double value = number.doubleValue();
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                return String.valueOf(value);
            }
            return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(number);
    }

    private static String message(RuntimeException ex) {
        String text = ex.getMessage();
        return text == null || text.isBlank() ? ex.getClass().getSimpleName() : text;
    }
}
