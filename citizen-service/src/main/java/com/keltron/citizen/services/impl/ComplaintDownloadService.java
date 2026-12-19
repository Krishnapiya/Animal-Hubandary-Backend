package com.keltron.citizen.services.impl;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keltron.citizen.dto.ComplaintDocumentDto;
import com.keltron.citizen.dto.ComplaintRegistrationViewDto;
import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfAction;
import com.lowagie.text.pdf.PdfOutline;
import com.lowagie.text.pdf.PdfWriter;

/**
 * Builds a complaint download package: a bookmarked PDF plus every attachment.
 */
@Service
public class ComplaintDownloadService {

    private static final Font TITLE_FONT =
            FontFactory.getFont(FontFactory.HELVETICA_BOLD, 14);

    private static final Font BOLD_FONT =
            FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11);

    private static final Font NORMAL_FONT =
            FontFactory.getFont(FontFactory.HELVETICA, 10);

    @Autowired
    private ComplaintRegistrationServiceImpl complaintService;

    /**
     * Returns a ZIP containing the complaint PDF and its attachments.
     *
     * @param complaintId complaint registration id
     * @return ZIP download response
     */
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> download(Long complaintId) {
        ComplaintRegistrationViewDto complaint =
                complaintService.getComplaint(complaintId);

        byte[] zipBytes = buildZip(complaint);
        String fileName = safeName(complaint.getComplaintNumber(), complaintId) + ".zip";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/zip"));
        headers.setContentDisposition(
                ContentDisposition.attachment().filename(fileName).build());

        return ResponseEntity.ok().headers(headers).body(zipBytes);
    }

    private byte[] buildZip(ComplaintRegistrationViewDto complaint) {
        try {
            String baseName = safeName(complaint.getComplaintNumber(), complaint.getId());
            byte[] pdfBytes = buildPdf(complaint);

            ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(zipOut)) {
                zip.putNextEntry(new ZipEntry(baseName + ".pdf"));
                zip.write(pdfBytes);
                zip.closeEntry();

                List<ComplaintDocumentDto> documents = complaint.getSupportingDocuments();
                if (documents != null) {
                    int index = 1;
                    for (ComplaintDocumentDto document : documents) {
                        Path file = resolveFile(document.getFilePath());
                        if (file == null) {
                            continue;
                        }

                        String entryName = "attachments/"
                                + index++
                                + "_"
                                + safeFileName(document.getFileName(), file);
                        zip.putNextEntry(new ZipEntry(entryName));
                        zip.write(Files.readAllBytes(file));
                        zip.closeEntry();
                    }
                }
            }

            return zipOut.toByteArray();
        } catch (Exception exception) {
            throw new RuntimeException("Failed to build complaint download", exception);
        }
    }

    private byte[] buildPdf(ComplaintRegistrationViewDto complaint) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 40, 40, 40, 40);
        PdfWriter writer = PdfWriter.getInstance(document, out);
        writer.setPageEvent(new ComplaintWatermarkPageEvent());
        document.open();

        PdfOutline root = writer.getRootOutline();

        addBookmark(document, root, "complaint-details", "Complaint Details");
        addCenter(document, "KERALA STATE ANIMAL WELFARE BOARD", TITLE_FONT);
        addCenter(document, "CITIZEN COMPLAINT", BOLD_FONT);
        addLine(document, "Complaint Number", complaint.getComplaintNumber());
        addLine(document, "Status", complaint.getStatus());
        addLine(document, "Place of Incident", complaint.getPlaceOfIncident());
        addLine(document, "Pet / Animal Name", complaint.getPetAnimalName());
        addLine(document, "Incident Date", String.valueOf(complaint.getIncidentDate()));
        addLine(document, "Description", complaint.getComplaintDescription());

        addBookmark(document, root, "attachments", "Attachments");
        document.add(new Paragraph("Attachments", BOLD_FONT));

        List<ComplaintDocumentDto> documents = complaint.getSupportingDocuments();
        if (documents == null || documents.isEmpty()) {
            document.add(new Paragraph("No attachments uploaded.", NORMAL_FONT));
        } else {
            int index = 1;
            for (ComplaintDocumentDto item : documents) {
                String bookmarkName = "attachment-" + index;
                String label = value(item.getDocumentTypeName()) + " - " + value(item.getFileName());
                addBookmark(document, root, bookmarkName, label);

                document.add(new Paragraph(index + ". " + label, BOLD_FONT));
                document.add(new Paragraph(
                        "Type: " + fileKind(item),
                        NORMAL_FONT));

                Path file = resolveFile(item.getFilePath());
                if (file != null && isImage(item, file)) {
                    Image image = Image.getInstance(file.toAbsolutePath().toString());
                    image.scaleToFit(480, 320);
                    image.setSpacingBefore(6);
                    image.setSpacingAfter(10);
                    document.add(image);
                } else if (file != null) {
                    document.add(new Paragraph(
                            "Included in this download package under attachments/.",
                            NORMAL_FONT));
                } else {
                    document.add(new Paragraph("File was not found on the server.", NORMAL_FONT));
                }

                index++;
            }
        }

        document.close();
        return out.toByteArray();
    }

    private void addBookmark(
            Document document,
            PdfOutline root,
            String destination,
            String title) throws Exception {

        Chunk chunk = new Chunk(" ", NORMAL_FONT);
        chunk.setLocalDestination(destination);
        document.add(chunk);
        new PdfOutline(
                root,
                PdfAction.gotoLocalPage(destination, false),
                title);
    }

    private void addCenter(Document document, String text, Font font) throws Exception {
        Paragraph paragraph = new Paragraph(text, font);
        paragraph.setAlignment(Element.ALIGN_CENTER);
        paragraph.setSpacingAfter(6);
        document.add(paragraph);
    }

    private void addLine(Document document, String label, String value) throws Exception {
        Paragraph paragraph = new Paragraph();
        paragraph.add(new Chunk(label + ": ", BOLD_FONT));
        paragraph.add(new Chunk(value(value), NORMAL_FONT));
        paragraph.setSpacingAfter(6);
        document.add(paragraph);
    }

    private Path resolveFile(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return null;
        }

        Path root = Paths.get(
                System.getProperty("user.home"),
                "Documents",
                "uploads",
                "documents").normalize();
        Path file = root.resolve(relativePath.replace("\\", "/")).normalize();

        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            return null;
        }

        return file;
    }

    private boolean isImage(ComplaintDocumentDto document, Path file) {
        String mime = document.getMimeType() == null
                ? ""
                : document.getMimeType().toLowerCase(Locale.ROOT);
        if (mime.startsWith("image/")) {
            return true;
        }

        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".png")
                || name.endsWith(".jpg")
                || name.endsWith(".jpeg")
                || name.endsWith(".gif")
                || name.endsWith(".webp");
    }

    private String fileKind(ComplaintDocumentDto document) {
        String mime = document.getMimeType() == null
                ? ""
                : document.getMimeType().toLowerCase(Locale.ROOT);
        if (mime.startsWith("image/")) {
            return "Image";
        }
        if (mime.startsWith("video/")) {
            return "Video";
        }
        if (mime.contains("pdf") || mime.contains("document")) {
            return "Document";
        }
        return mime.isBlank() ? "File" : mime;
    }

    private String value(Object raw) {
        if (raw == null) {
            return "-";
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() || "null".equals(text) ? "-" : text;
    }

    private String safeName(String complaintNumber, Long complaintId) {
        if (complaintNumber == null || complaintNumber.isBlank()) {
            return "complaint-" + complaintId;
        }
        return complaintNumber.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    private String safeFileName(String fileName, Path file) {
        String name = fileName == null || fileName.isBlank()
                ? file.getFileName().toString()
                : fileName;
        return name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }
}
