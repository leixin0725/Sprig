package com.sprig.document.odf;

import com.sprig.application.SprigException;
import org.odftoolkit.odfdom.doc.OdfDocument;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 文档内 draw:image 的全局编号（文档顺序，1 起）与提取。 */
final class OdfImages {

    record Ref(int index, String href, boolean external, Element frame) {
    }

    private final List<Ref> refs = new ArrayList<>();
    private final Map<Element, Ref> byElement = new IdentityHashMap<>();

    private OdfImages() {
    }

    static OdfImages collect(Element root) {
        OdfImages images = new OdfImages();
        for (Element element : OdfDom.descendants(root)) {
            if (!OdfDom.is(element, OdfDom.NS_DRAW, "image")) {
                continue;
            }
            String href = OdfDom.attrOr(element, OdfDom.NS_XLINK, "href", "");
            Element frame = nearestFrame(element);
            Ref ref = new Ref(images.refs.size() + 1, href, OdfMedia.isExternal(href), frame);
            images.refs.add(ref);
            images.byElement.put(element, ref);
        }
        return images;
    }

    private static Element nearestFrame(Element image) {
        Element current = OdfDom.parentElement(image);
        while (current != null) {
            if (OdfDom.is(current, OdfDom.NS_DRAW, "frame", "custom-shape", "g", "rect", "circle", "ellipse",
                    "polygon", "polyline", "path", "connector", "line", "measure", "caption")) {
                return current;
            }
            if (OdfDom.is(current, OdfDom.NS_PRESENTATION, "notes")) {
                return null;
            }
            current = OdfDom.parentElement(current);
        }
        return null;
    }

    List<Ref> all() {
        return List.copyOf(refs);
    }

    int count() {
        return refs.size();
    }

    Ref byIndex(int index) {
        if (index < 1 || index > refs.size()) {
            throw new SprigException("嵌入图片序号 " + index + " 超出范围（共 " + refs.size() + " 张）");
        }
        return refs.get(index - 1);
    }

    Ref byElement(Element image) {
        return byElement.get(image);
    }

    /** 供概览/读取使用的简短描述；外部链接、缺失、超限或无法解码都不抛异常。 */
    static String describe(OdfDocument document, Ref ref) {
        if (ref.external()) {
            return "外部链接（出于安全与离线限制，未读取）";
        }
        try {
            byte[] bytes = OdfMedia.embeddedBytes(document, ref.href(), OdfMedia.MAX_IMAGE_BYTES);
            if (bytes == null) {
                return "嵌入数据缺失";
            }
            int[] size = OdfMedia.imageSize(bytes);
            return size == null ? "像素尺寸未知（无法识别或超过 64MP）" : size[0] + "×" + size[1];
        } catch (RuntimeException ex) {
            return "无法读取（" + OdfContainer.message(ex) + "）";
        }
    }

    static String shortHref(Ref ref) {
        if (ref.external()) {
            return "外部链接";
        }
        String href = ref.href() == null ? "" : ref.href();
        return href.length() > 80 ? "…" + href.substring(href.length() - 79) : href;
    }
}
