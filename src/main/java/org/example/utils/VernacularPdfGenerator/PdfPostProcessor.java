package org.example.utils.VernacularPdfGenerator;

import com.lowagie.text.DocumentException;
import com.lowagie.text.Font;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfGState;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfStamper;
import com.lowagie.text.pdf.TextField;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PdfPostProcessor {

    private static final Logger logger = LoggerFactory.getLogger(PdfPostProcessor.class);

    private PdfPostProcessor() {}

    public static int addTextToBottomInAllPage(String sourceFileLocationOnLocal,
        String targetFileLocationOnLocal, String text) throws DocumentException, IOException {
        PdfReader reader = null;
        PdfStamper stamper = null;
        ByteArrayOutputStream baos = null;
        FileOutputStream fileOutputStream = null;
        try {
            reader  = new PdfReader(sourceFileLocationOnLocal);
            baos    = new ByteArrayOutputStream();
            stamper = new PdfStamper(reader, baos);
            Rectangle pageSize = stamper.getReader().getPageSize(1);
            float lowerLeftX  = pageSize.getLeft() + 20.0F;
            float lowerLeftY  = pageSize.getBottom(20.0F);
            float upperRightX = pageSize.getRight();
            float upperRightY = pageSize.getBottom(40.0F);
            TextField field = new TextField(stamper.getWriter(),
                new Rectangle(lowerLeftX, lowerLeftY, upperRightX, upperRightY), "HiddenText");
            field.setFontSize(8.0F);
            field.setText(text);
            field.setOptions(1);
            for (int pageNumber = 1; pageNumber <= reader.getNumberOfPages(); pageNumber++) {
                stamper.addAnnotation(field.getTextField(), pageNumber);
            }
            stamper.close();
            fileOutputStream = new FileOutputStream(targetFileLocationOnLocal);
            int fileSize = baos.size();
            IOUtils.write(baos.toByteArray(), fileOutputStream);
            return fileSize;
        } finally {
            IOUtils.closeQuietly(baos);
            closePdfStamper(stamper);
            closePdfReader(reader);
            IOUtils.closeQuietly(fileOutputStream);
        }
    }

    public static void stampPdfWithTextWatermark(String src, String dest, String text)
        throws IOException, DocumentException {
        PdfReader reader     = null;
        PdfStamper stamper   = null;
        FileOutputStream fos = null;
        try {
            reader  = new PdfReader(src);
            int n   = reader.getNumberOfPages();
            fos     = new FileOutputStream(dest);
            stamper = new PdfStamper(reader, fos);
            stamper.setRotateContents(false);
            Font f    = new Font(Font.HELVETICA, 35.0F);
            Phrase p  = new Phrase(text, f);
            PdfGState gs1 = new PdfGState();
            gs1.setFillOpacity(0.24F);
            for (int i = 1; i <= n; i++) {
                Rectangle pagesize = reader.getPageSize(i);
                float x = (pagesize.getLeft() + pagesize.getRight()) / 2.0F;
                float y = (pagesize.getTop()  + pagesize.getBottom()) / 2.0F;
                PdfContentByte over = stamper.getOverContent(i);
                over.saveState();
                over.setGState(gs1);
                ColumnText.showTextAligned(over, 1, p, x, y, 30.0F);
                over.restoreState();
            }
        } finally {
            closePdfStamper(stamper);
            IOUtils.closeQuietly(fos);
            closePdfReader(reader);
        }
    }

    private static void closePdfReader(PdfReader reader) {
        if (reader != null) reader.close();
    }

    private static void closePdfStamper(PdfStamper stamper) {
        if (stamper != null) {
            try { stamper.close(); }
            catch (Exception e) { logger.debug(PdfGeneratorLog.message("Unable to close PdfStamper"), e); }
        }
    }
}
