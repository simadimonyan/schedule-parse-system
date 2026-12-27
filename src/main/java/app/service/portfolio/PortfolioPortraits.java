package app.service.portfolio;

import nu.pattern.OpenCV;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.opencv.core.*;
import org.opencv.imgproc.Imgproc;
import org.opencv.objdetect.CascadeClassifier;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class PortfolioPortraits {
    private static final String MODEL = "/portfolio/haarcascade_frontalface_default.xml";
    private final CascadeClassifier detector;

    record Result(String status, byte[] jpeg) {
        Result(String status) { this(status, null); }
    }

    static boolean available() {
        return PortfolioPortraits.class.getResource(MODEL) != null;
    }

    PortfolioPortraits() throws IOException {
        // OpenCV loads a cascade by filename. Copy only the public model from the classpath.
        try (var resource = PortfolioPortraits.class.getResourceAsStream(MODEL)) {
            if (resource == null) throw new IOException("Missing face detector");
            OpenCV.loadLocally();
            var model = Files.createTempFile("schedule-cascade-", ".xml");
            try {
                Files.copy(resource, model, StandardCopyOption.REPLACE_EXISTING);
                detector = new CascadeClassifier(model.toString());
                if (detector.empty()) throw new IOException("Invalid face detector");
            } finally {
                Files.deleteIfExists(model);
            }
        } catch (LinkageError e) {
            throw new IOException("Face detector unavailable", e);
        }
    }

    static boolean mentionsName(String heading, String name) {
        String normalized = ImsitIndex.normalize(name);
        String text = ImsitIndex.normalize(heading);
        text = text.substring(0, Math.min(700, text.length()));
        if (contains(text, normalized)) return true;
        String[] parts = normalized.split(" ");
        if (parts.length != 3 || !parts[2].endsWith("вна")) return false;
        String first = parts[1];
        if (first.equals("любовь")) first = "любови";
        else if (first.endsWith("а") || first.endsWith("ия"))
            first = first.substring(0, first.length() - 1) + (first.endsWith("ия") ? "и" : "ы");
        else return false;
        String last = parts[0].replaceFirst("(ов|ев|ин)а$", "$1ой");
        return contains(text, last + " " + first + " " + parts[2].replaceFirst("а$", "ы"));
    }

    private static boolean contains(String text, String name) {
        // Names are validated against the Cyrillic-only index grammar before this point.
        String letters = String.join(" *", name.replace(" ", "").split(""));
        return Pattern.compile("(?<![а-я-])" + letters + "(?![а-я-])").matcher(text).find();
    }

    Result read(byte[] pdf, String name) throws IOException {
        try (var doc = Loader.loadPDF(pdf)) {
            if (!doc.getCurrentAccessPermission().canExtractContent()) return new Result("restricted");
            if (doc.getNumberOfPages() == 0) return new Result("unreadable");
            var text = new PDFTextStripper();
            text.setEndPage(1);
            if (!mentionsName(text.getText(doc), name)) return new Result("name_mismatch");
            var images = new ArrayList<PDImageXObject>();
            if (!collect(doc.getPage(0).getResources(), images, 0) || images.isEmpty())
                return new Result("uncertain_image");
            images.removeIf(i -> Math.min(i.getWidth(), i.getHeight()) < 100);
            if (images.size() != 1) return new Result("uncertain_image");
            var image = images.getFirst();
            if ((long) image.getHeight() * image.getWidth() > 16_000_000) return new Result("image_size");
            var photo = resize(image.getImage());
            if (!oneFace(photo)) return new Result("uncertain_portrait");
            var data = encode(photo);
            return data.length > 512 * 1024 ? new Result("image_size") : new Result("photo", data);
        }
    }

    private static boolean collect(PDResources resources, List<PDImageXObject> images, int depth) throws IOException {
        if (resources == null || depth > 4) return false;
        int count = 0;
        for (var name : resources.getXObjectNames()) {
            if (++count > 12) return false;
            var obj = resources.getXObject(name);
            if (obj instanceof PDImageXObject image) {
                images.add(image);
                if (images.size() > 3) return false;
            } else if (obj instanceof PDFormXObject form && !collect(form.getResources(), images, depth + 1)) return false;
        }
        return true;
    }

    private boolean oneFace(BufferedImage photo) {
        int width = photo.getWidth(), height = photo.getHeight();
        var pixels = new Mat(height, width, CvType.CV_8UC3);
        var luma = new Mat();
        var gray = new Mat();
        var faces = new MatOfRect();
        try {
            pixels.put(0, 0, ((DataBufferByte) photo.getRaster().getDataBuffer()).getData());
            Imgproc.cvtColor(pixels, luma, Imgproc.COLOR_BGR2GRAY);
            double scale = Math.min(1.0, 600.0 / Math.max(width, height));
            Imgproc.resize(luma, gray, new Size(Math.round(width * scale), Math.round(height * scale)),
                    0, 0, Imgproc.INTER_AREA);
            int min = Math.max(30, Math.min(gray.rows(), gray.cols()) / 5);
            detector.detectMultiScale(gray, faces, 1.1, 5, 0, new Size(min, min), new Size());
            return faces.total() == 1;
        } finally {
            faces.release();
            gray.release();
            luma.release();
            pixels.release();
        }
    }

    private static BufferedImage resize(BufferedImage src) {
        double ratio = Math.min(1, 1200.0 / Math.max(src.getWidth(), src.getHeight()));
        var dst = new BufferedImage(Math.max(1, (int) Math.round(src.getWidth() * ratio)),
                Math.max(1, (int) Math.round(src.getHeight() * ratio)), BufferedImage.TYPE_3BYTE_BGR);
        var graphics = dst.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(src, 0, 0, dst.getWidth(), dst.getHeight(), null);
        } finally {
            graphics.dispose();
        }
        return dst;
    }

    private static byte[] encode(BufferedImage image) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var out = new ByteArrayOutputStream();
        try (var target = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(target);
            var options = writer.getDefaultWriteParam();
            options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            options.setCompressionQuality(0.89f);
            writer.write(null, new IIOImage(image, null, null), options);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
