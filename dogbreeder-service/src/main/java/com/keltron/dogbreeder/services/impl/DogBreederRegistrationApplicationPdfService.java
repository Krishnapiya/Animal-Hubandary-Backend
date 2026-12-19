package com.keltron.dogbreeder.services.impl;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.keltron.dogbreeder.entity.DogBreederApplicationDocument;
import com.keltron.dogbreeder.repository.DogBreederApplicationDocumentRepository;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;

@Service
public class DogBreederRegistrationApplicationPdfService {

    private static final Font TITLE_FONT =
            FontFactory.getFont(FontFactory.HELVETICA_BOLD, 14);

    private static final Font SUBTITLE_FONT =
            FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11);

    private static final Font BOLD_FONT =
            FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10);

    private static final Font NORMAL_FONT =
            FontFactory.getFont(FontFactory.HELVETICA, 10);

    private static final Long SIGNATURE_DOCUMENT_TYPE_ID = 14L;

    private static final String[] SIGNATURE_TYPE_CODES = {
            "APPLICANT_SIGNATURE",
            "SIGNATURE"
    };

    @Value("${dogbreeder.document.upload-root:}")
    private String configuredUploadRoot;

    @Value("${application.document.upload-dir:}")
    private String uploadDir;

    @Autowired
    private DogBreederApplicationDocumentRepository documentRepository;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * Generates the dog breeder registration PDF as raw bytes.
     */
    @Transactional(readOnly = true)
    public byte[] generateApplicationPdf(Long applicationId, Map<String, Object> applicationData) {
        try {
            return buildApplicationPdf(applicationData, applicationId);
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate dog breeder application PDF", e);
        }
    }

    /**
     * Builds a ZIP containing the application PDF and all uploaded attachments.
     */
    @Transactional(readOnly = true)
    public byte[] generateApplicationZip(Long applicationId, Map<String, Object> applicationData) {
        try {
            Map<String, Object> flat = flattenPreview(applicationData);
            byte[] pdfBytes = buildApplicationPdf(flat, applicationId);

            String appNo = value(flat.get("applicationNumber"));
            String pdfFileName = !appNo.equals("-")
                    ? appNo + ".pdf"
                    : "DogBreederApplication-" + applicationId + ".pdf";

            ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(zipOut)) {
                // Add Application PDF
                ZipEntry pdfEntry = new ZipEntry(pdfFileName);
                zip.putNextEntry(pdfEntry);
                zip.write(pdfBytes);
                zip.closeEntry();

                // Fetch attached documents from DB
                List<DogBreederApplicationDocument> documents =
                        documentRepository.findByApplication_Id(applicationId);

                Set<String> usedNames = new HashSet<>();
                usedNames.add(pdfFileName.toLowerCase(Locale.ROOT));

                int index = 1;
                int attachedCount = 0;
                for (DogBreederApplicationDocument document : documents) {
                    if (document.getFilePath() == null || document.getFilePath().isBlank()) {
                        continue;
                    }

                    Path filePath = resolveExistingDocumentPath(document.getFilePath());
                    if (filePath == null) {
                        System.out.println("ZIP skip missing attachment: " + document.getFilePath());
                        continue;
                    }

                    String entryName = buildAttachmentEntryName(document, index++, usedNames);

                    ZipEntry attachmentEntry = new ZipEntry("attachments/" + entryName);
                    zip.putNextEntry(attachmentEntry);
                    zip.write(Files.readAllBytes(filePath));
                    zip.closeEntry();
                    attachedCount++;
                }

                System.out.println("ZIP attachments included = " + attachedCount + " for applicationId = " + applicationId);
            }

            return zipOut.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate dog breeder application ZIP", e);
        }
    }

    /**
     * Builds download response with ZIP content containing PDF + attachments.
     */
    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> downloadApplication(Long applicationId, Map<String, Object> applicationData) {
        Map<String, Object> flat = flattenPreview(applicationData);
        byte[] zipBytes = generateApplicationZip(applicationId, flat);

        String appNo = value(flat.get("applicationNumber"));
        String fileName = !appNo.equals("-")
                ? appNo + ".zip"
                : "DogBreederApplication-" + applicationId + ".zip";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/zip"));
        headers.setContentDisposition(
                ContentDisposition.attachment()
                        .filename(fileName)
                        .build());

        return ResponseEntity.ok()
                .headers(headers)
                .body(zipBytes);
    }

    /**
     * Copies nested preview sections onto the map the form PDF reads.
     *
     * @param data preview payload from the application service
     * @return flat field map used by the PDF layout
     */
    private Map<String, Object> flattenPreview(Map<String, Object> data) {
        Map<String, Object> flat = new HashMap<>();
        if (data != null) {
            flat.putAll(data);
            copyScalars(flat, data.get("registrationDetails"));
            copyScalars(flat, data.get("breederDetails"));
        }

        Map<String, Object> facility = asMap(data == null ? null : data.get("facilityDetails"));
        Map<String, Object> declaration = asMap(data == null ? null : data.get("declarationDetails"));

        if (facility != null) {
            flat.put("infrastructureDetails", joinLines(
                    text(facility.get("accommodationInfrastructure")),
                    labeled("Working hours", facility.get("workingHours")),
                    labeled("Holiday", facility.get("holiday")),
                    labeled("Ventilation", availability(
                            facility.get("ventilationAvailable"),
                            facility.get("ventilationArrangement"))),
                    labeled("Lighting", availability(
                            facility.get("lightingAvailable"),
                            facility.get("lightingArrangement"))),
                    labeled("Heating or cooling", availability(
                            facility.get("heatingCoolingAvailable"),
                            facility.get("heatingCoolingArrangement"))),
                    labeled("Food storage", availability(
                            facility.get("foodStorageAvailable"),
                            facility.get("foodStorageArrangement"))),
                    labeled("Cages and enclosures", facility.get("cageEnclosureDetails"))
            ));
            flat.put("veterinarySupportDetails", availability(
                    facility.get("veterinarySupportAvailable"),
                    facility.get("veterinarySupportArrangement")));
            flat.put("sanitationWasteDetails", joinLines(
                    availability(
                            facility.get("cleanlinessWasteAvailable"),
                            facility.get("cleanlinessWasteArrangement")),
                    availability(
                            facility.get("deadAnimalDisposalAvailable"),
                            facility.get("deadAnimalDisposalArrangement"))
            ));
        }

        if (declaration != null) {
            flat.put("declarationPlace", declaration.get("declarationPlace"));
            flat.put("declarationDate", declaration.get("declarationDate"));
            flat.put("affidavitDeponentName", declaration.get("applicantName"));
        }

        if (flat.get("establishmentName") == null) {
            flat.put("establishmentName", flat.get("breederName"));
        }

        List<Map<String, Object>> breeds = extractList(
                data == null ? null : data.get("breedDetails"));
        if (!breeds.isEmpty()) {
            List<Map<String, Object>> dogs = new ArrayList<>();
            for (Map<String, Object> breed : breeds) {
                Map<String, Object> dog = new HashMap<>();
                dog.put("breed", breed.get("breedName"));
                dog.put("gender", breed.get("gender"));
                dog.put("age", breed.get("ageDescription"));
                dog.put("dogCount", breed.get("dogCount"));
                dog.put("remarks", breed.get("dogCount") == null
                        ? ""
                        : "Count: " + breed.get("dogCount"));
                dogs.add(dog);
            }
            flat.put("dogs", dogs);
        }

        if (flat.get("supportingDocuments") == null && data != null) {
            flat.put("supportingDocuments", data.get("documentDetails"));
        }

        return flat;
    }

    private void copyScalars(Map<String, Object> target, Object source) {
        Map<String, Object> map = asMap(source);
        if (map == null) {
            return;
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            Object value = entry.getValue();
            if (value == null || value instanceof Map || value instanceof List) {
                continue;
            }
            target.putIfAbsent(entry.getKey(), value);
        }
    }

    private Map<String, Object> asMap(Object value) {
        if (value == null) {
            return null;
        }
        try {
            Map<String, Object> result = objectMapper.convertValue(
                    value,
                    new TypeReference<Map<String, Object>>() {});
            return result == null || result.isEmpty() ? null : result;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String labeled(String label, Object value) {
        String text = text(value);
        if (text == null) {
            return null;
        }
        return label + ": " + text;
    }

    private String availability(Object available, Object arrangement) {
        String detail = text(arrangement);
        if (Boolean.TRUE.equals(available)) {
            return detail == null ? "Yes" : "Yes. " + detail;
        }
        if (Boolean.FALSE.equals(available)) {
            return "No";
        }
        return detail;
    }

    private String joinLines(String... lines) {
        StringBuilder builder = new StringBuilder();
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append(line);
        }
        return builder.toString();
    }

    private byte[] buildApplicationPdf(Map<String, Object> source, Long applicationId) throws Exception {
        Map<String, Object> data = flattenPreview(source);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.A4, 40, 40, 40, 40);

        PdfWriter writer = PdfWriter.getInstance(document, out);
        writer.setPageEvent(new WatermarkPageEvent());

        document.open();

        addCenter(document, "KERALA STATE ANIMAL WELFARE BOARD", TITLE_FONT);
        addCenter(document, "THE FIRST SCHEDULE", SUBTITLE_FONT);
        addCenter(document, "[rules 4(2) and 5(1)] FORM - I", NORMAL_FONT);
        addBlank(document);
        addCenter(
                document,
                "APPLICATION FOR REGISTRATION OF BREEDER IN RESPECT OF AN ESTABLISHMENT",
                BOLD_FONT);
        addBlank(document);

        addText(document, "To,", NORMAL_FONT);
        addText(document,
                "Member Secretary/Convenor\n"
                        + "Kerala State Animal Welfare Board,\n"
                        + "Directorate of Animal Husbandry, 6th Floor, Vikas Bhavan,\n"
                        + "Thiruvananthapuram-33\n"
                        + "email: sawbkerala@gmail.com",
                NORMAL_FONT);
        addBlank(document);

        addText(document,
                "Subject: Application for registration of breeder in respect of an establishment",
                BOLD_FONT);
        addBlank(document);

        Map<String, Object> breederMap = extractMap(data.get("breederDetails"));

        String ownerName = value(data.get("breederName"));
        if ("-".equals(ownerName)) {
            ownerName = value(breederMap.get("breederName"));
        }
        String panNumber = value(breederMap.get("panNumber"));
        if ("-".equals(panNumber)) {
            panNumber = value(data.get("panNumber"));
        }
        String address = formatAddress(data);

        Map<String, Object> facility = asMap(data.get("facilityDetails"));
        Map<String, Object> declaration = asMap(data.get("declarationDetails"));

        if ("-, -, - - -".equals(address) || address.startsWith("-, -")) {
            address = formatAddress(breederMap);
        }

        String introduction = "Sir,\n\n"
                + "I/We " + ownerName + " r/o " + address
                + " with office address " + address
                + " do hereby apply for registration to operate / continue operating a Dog Breeding Establishment, the particulars of which are set out below :-";

        addText(document, introduction, NORMAL_FONT);
        addBlank(document);

        // Questionnaires
        addQuestion(document, "1. Name and address of the Dog Breeding Establishment :", value(data.get("establishmentName")) + "\n" + address);
        addQuestion(document, "1A. PAN Card Number :", panNumber);
        addQuestion(document, "2. Name and address of the Breeder / Owner :", ownerName + "\n" + address);
        addQuestion(document, "3. Telephone Number (Mobile / Landline) :", value(data.get("contactMobile")));
        addQuestion(document, "4. Infrastructure and Accommodation Details :", value(data.get("infrastructureDetails")));
        addQuestion(document, "5. Veterinary Support Arrangement :", value(data.get("veterinarySupportDetails")));
        addQuestion(document, "6. Sanitation, Waste & Excreta Disposal Arrangements :", value(data.get("sanitationWasteDetails")));

        // Dog Details Table
        Paragraph title = new Paragraph("7. Details of Dogs proposed to be bred / housed in the Establishment", BOLD_FONT);
        title.setSpacingBefore(8);
        title.setSpacingAfter(8);
        document.add(title);


        List<Map<String, Object>> dogsList = extractList(data.get("dogs"));

        addText(document,
                "Sir, I/We " + ownerName
                        + " r/o " + address
                        + " with office address " + address
                        + " do hereby apply for a registration as breeder in respect of the establishment "
                        + value(data.get("establishmentName"))
                        + " in accordance with the particulars set out below :-",
                NORMAL_FONT);
        addBlank(document);

        addQuestion(document, "1) Name and address of the applicant (breeder):", ownerName + "\n" + address);
        addQuestion(document, "2) Name and address of the establishment:", value(data.get("establishmentName")) + "\n" + address);
        addQuestion(document, "3) Telephone number:", value(data.get("contactMobile")));
        addQuestion(document, "4) Details of accommodation and infrastructure available at proposed establishment:",
                facilityValue(facility, "accommodationInfrastructure"));
        addQuestion(document, "5) Working hours and rest day, i.e. day on which establishment shall remain closed:",
                joinLines(
                        labeled("Working hours", facility == null ? null : facility.get("workingHours")),
                        labeled("Rest day", facility == null ? null : facility.get("holiday"))));
        addQuestion(document, "6) Ventilation arrangement:",
                availability(
                        facility == null ? null : facility.get("ventilationAvailable"),
                        facility == null ? null : facility.get("ventilationArrangement")));
        addQuestion(document, "7) Lighting arrangement:",
                availability(
                        facility == null ? null : facility.get("lightingAvailable"),
                        facility == null ? null : facility.get("lightingArrangement")));
        addQuestion(document, "8) Heating or cooling arrangement, and manner in which comfortable temperature will be maintained for all pet animals:",
                availability(
                        facility == null ? null : facility.get("heatingCoolingAvailable"),
                        facility == null ? null : facility.get("heatingCoolingArrangement")));
        addQuestion(document, "9) Arrangements for food storage:",
                availability(
                        facility == null ? null : facility.get("foodStorageAvailable"),
                        facility == null ? null : facility.get("foodStorageArrangement")));
        addQuestion(document, "10) Cleanliness, how proposed to be maintained, and arrangements for removal of animal excreta and waste:",
                availability(
                        facility == null ? null : facility.get("cleanlinessWasteAvailable"),
                        facility == null ? null : facility.get("cleanlinessWasteArrangement")));
        addQuestion(document, "11) Arrangement for disposal of animal that die:",
                availability(
                        facility == null ? null : facility.get("deadAnimalDisposalAvailable"),
                        facility == null ? null : facility.get("deadAnimalDisposalArrangement")));
        addQuestion(document, "12) Arrangement for medical and veterinary support:",
                availability(
                        facility == null ? null : facility.get("veterinarySupportAvailable"),
                        facility == null ? null : facility.get("veterinarySupportArrangement")));
        addQuestion(document, "13) Details of dogs proposed to be bred in the establishment:", dogSummary(dogsList));
        addQuestion(document, "a) Breeds and number of dogs of each breed:", breedSummary(dogsList));
        addQuestion(document, "b) Age of each of dog:", ageSummary(dogsList));
        addQuestion(document, "c) Accommodation and number and size of cages and enclosures:",
                facilityValue(facility, "cageEnclosureDetails"));
        addQuestion(document, "14) Qualification and experience of the applicant (breeder) in respect of breeding:",
                declaration == null ? "-" : value(declaration.get("qualificationExperience")));
        addQuestion(document, "15) Details of cheque or demand draft number for payment of fee:", "Online Payment");

        Paragraph bankTitle = new Paragraph("Bank Details:", BOLD_FONT);
        bankTitle.setSpacingBefore(8);
        document.add(bankTitle);
        addText(document,
                "Name of the Bank: Kerala Gramin Bank\n"
                        + "Account Number: 40341111002087\n"
                        + "IFSC Code: KLGB0040341\n"
                        + "Name of Branch: Main Branch, Trivandrum GPO (PO)\n"
                        + "Thiruvananthapuram Dist, 695001",
                NORMAL_FONT);
        addBlank(document);

        addText(document,
                "I/We do hereby declare that the information provided by us is accurate and true.",
                NORMAL_FONT);
        addBlank(document);

        addSignatureBlock(
                document,
                data,
                applicationId,
                value(declaration == null ? data.get("declarationPlace") : declaration.get("declarationPlace")),
                value(declaration == null ? data.get("declarationDate") : declaration.get("declarationDate")));

        document.newPage();

        Paragraph documentTitle = new Paragraph("SUPPORTING DOCUMENTS", TITLE_FONT);
        documentTitle.setAlignment(Element.ALIGN_CENTER);
        document.add(documentTitle);
        addBlank(document);

        List<Map<String, Object>> docsList = extractList(data.get("supportingDocuments"));
        addSupportingDocumentsTable(document, docsList);

        // Page 3: Affidavit
        document.newPage();

        addCenter(document, "AFFIDAVIT", TITLE_FONT);
        addBlank(document);

        Paragraph affidavit = new Paragraph(
                "I " + value(data.get("affidavitDeponentName"))
                        + " residing at " + formatAddress(data)
                        + " do hereby solemnly affirm and state as follows :-",
                NORMAL_FONT);
        affidavit.setSpacingAfter(15);
        document.add(affidavit);

        addText(document, "1. I do hereby follow the Prevention of Cruelty to Animals (Dog Breeding and Marketing) Rules, 2017.", NORMAL_FONT);
        addText(document, "2. I do hereby abide by all the rules laid down from time to time by Animal Welfare Board of India.", NORMAL_FONT);
        addText(document, "3. I do hereby undertake to fulfil all conditions mentioned in the registration rules.", NORMAL_FONT);
        addText(document, "4. I do hereby accept cancellation of my registration certificate in case of misconduct / irregularities.", NORMAL_FONT);
        addText(document, "5. I do hereby declare that this affidavit is true and correct to the best of my knowledge and belief.", NORMAL_FONT);

        addBlank(document);
        addBlank(document);
        addText(document, "Solemnly affirmed and signed", NORMAL_FONT);
        addBlank(document);

        Paragraph deponent = new Paragraph("Deponent", BOLD_FONT);
        deponent.setAlignment(Element.ALIGN_RIGHT);
        document.add(deponent);
        addBlank(document);

        addText(document,
                "This day " + value(data.get("declarationDate"))
                        + " at " + value(data.get("declarationPlace"))
                        + " before me.",
                NORMAL_FONT);

        document.close();
        return out.toByteArray();
    }

    private void addDogTable(Document document, List<Map<String, Object>> dogs) throws Exception {
        PdfPTable table = new PdfPTable(5);
        table.setWidthPercentage(100);
        table.setWidths(new float[] {2.5f, 2.5f, 1.5f, 2.0f, 3.5f});

        table.addCell(headerCell("Breed"));
        table.addCell(headerCell("Gender"));
        table.addCell(headerCell("Microchip No"));
        table.addCell(headerCell("Age"));
        table.addCell(headerCell("Remarks"));

        if (dogs != null && !dogs.isEmpty()) {
            for (Map<String, Object> dog : dogs) {
                table.addCell(normalCell(value(dog.get("breed"))));
                table.addCell(normalCell(value(dog.get("gender"))));
                table.addCell(normalCell(value(dog.get("microchipNumber"))));
                table.addCell(normalCell(value(dog.get("age"))));
                table.addCell(normalCell(value(dog.get("remarks"))));
            }
        } else {
            PdfPCell cell = new PdfPCell(new Paragraph("No dogs registered", NORMAL_FONT));
            cell.setColspan(5);
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(8);
            table.addCell(cell);
        }

        document.add(table);
    }

    private void addSupportingDocumentsTable(Document document, List<Map<String, Object>> docs) throws Exception {
        PdfPTable table = new PdfPTable(3);
        table.setWidthPercentage(100);
        table.setWidths(new float[] {1, 4, 5});

        table.addCell(headerCell("Sl No"));
        table.addCell(headerCell("Document Type"));
        table.addCell(headerCell("File Name"));

        if (docs != null && !docs.isEmpty()) {
            int index = 1;
            for (Map<String, Object> doc : docs) {
                table.addCell(normalCell(String.valueOf(index++)));
                table.addCell(normalCell(value(doc.get("documentTypeName"))));
                table.addCell(normalCell(value(doc.get("fileName"))));
            }
        } else {
            PdfPCell cell = new PdfPCell(new Paragraph("No Supporting Documents Uploaded", NORMAL_FONT));
            cell.setColspan(3);
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(8);
            table.addCell(cell);
        }

        document.add(table);
    }

    private String facilityValue(Map<String, Object> facility, String key) {
        return facility == null ? "-" : value(facility.get(key));
    }

    private String dogSummary(List<Map<String, Object>> dogs) {
        if (dogs == null || dogs.isEmpty()) {
            return "-";
        }
        return dogs.size() + " breed record(s)";
    }

    private String breedSummary(List<Map<String, Object>> dogs) {
        if (dogs == null || dogs.isEmpty()) {
            return "-";
        }
        StringBuilder summary = new StringBuilder();
        for (Map<String, Object> dog : dogs) {
            if (summary.length() > 0) {
                summary.append('\n');
            }
            summary.append(value(dog.get("breed")))
                    .append(" - ")
                    .append(value(dog.get("dogCount")))
                    .append(" (")
                    .append(value(dog.get("gender")))
                    .append(")");
        }
        return summary.toString();
    }

    private String ageSummary(List<Map<String, Object>> dogs) {
        if (dogs == null || dogs.isEmpty()) {
            return "-";
        }
        StringBuilder summary = new StringBuilder();
        for (Map<String, Object> dog : dogs) {
            if (summary.length() > 0) {
                summary.append('\n');
            }
            summary.append(value(dog.get("breed")))
                    .append(": ")
                    .append(value(dog.get("age")));
        }
        return summary.toString();
    }

    private void addSignatureBlock(
            Document document,
            Map<String, Object> data,
            Long applicationId,
            String place,
            String date) throws Exception {

        PdfPTable signTable = new PdfPTable(3);
        signTable.setWidthPercentage(100);
        signTable.setWidths(new float[] {2, 2, 2});
        signTable.setKeepTogether(true);

        PdfPCell placeCell = new PdfPCell(new Paragraph("Place: " + place, NORMAL_FONT));
        placeCell.setBorder(PdfPCell.NO_BORDER);
        placeCell.setVerticalAlignment(Element.ALIGN_BOTTOM);
        signTable.addCell(placeCell);

        PdfPCell signatureCell = new PdfPCell();
        signatureCell.setBorder(PdfPCell.NO_BORDER);
        signatureCell.setHorizontalAlignment(Element.ALIGN_CENTER);
        signatureCell.addElement(new Paragraph("Signature of Applicant", BOLD_FONT));

        Optional<Path> signaturePath = findSignatureFilePath(data, applicationId);
        if (signaturePath.isPresent()) {
            Image image = Image.getInstance(signaturePath.get().toAbsolutePath().toString());
            image.scaleToFit(140, 60);
            signatureCell.addElement(image);
        }

        signTable.addCell(signatureCell);

        PdfPCell dateCell = new PdfPCell(new Paragraph("Date: " + date, NORMAL_FONT));
        dateCell.setBorder(PdfPCell.NO_BORDER);
        dateCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        dateCell.setVerticalAlignment(Element.ALIGN_BOTTOM);
        signTable.addCell(dateCell);

        document.add(signTable);
    }

    private Optional<Path> findSignatureFilePath(Map<String, Object> data, Long applicationId) {
        List<Map<String, Object>> docs = extractList(data.get("supportingDocuments"));
        if (docs != null) {
            for (Map<String, Object> doc : docs) {
                if (!isSignatureDocument(doc)) {
                    continue;
                }

                String filePath = value(doc.get("filePath"));
                if (filePath.equals("-") || !isImageFile(filePath)) {
                    continue;
                }

                Path resolved = resolveExistingDocumentPath(filePath);
                if (resolved != null) {
                    return Optional.of(resolved);
                }
            }
        }

        for (String code : SIGNATURE_TYPE_CODES) {
            Optional<DogBreederApplicationDocument> document =
                    documentRepository.findFirstByApplication_IdAndDocumentType_Code(applicationId, code);

            if (document.isPresent() && document.get().getFilePath() != null && !document.get().getFilePath().isBlank()) {
                Path resolved = resolveExistingDocumentPath(document.get().getFilePath());
                if (resolved != null && Files.exists(resolved)) {
                    return Optional.of(resolved);
                }
            }
        }

        return Optional.empty();
    }

    private boolean isSignatureDocument(Map<String, Object> document) {
        Object typeId = document.get("documentTypeId");
        Object documentType = document.get("documentType");
        if (typeId == null && documentType instanceof Map<?, ?> type) {
            typeId = type.get("id");
        }

        if (typeId != null && SIGNATURE_DOCUMENT_TYPE_ID.toString().equals(String.valueOf(typeId))) {
            return true;
        }

        String typeName = value(document.get("documentTypeName")).toLowerCase(Locale.ROOT);
        String typeCode = value(document.get("documentTypeCode")).toLowerCase(Locale.ROOT);

        if (documentType instanceof Map<?, ?> type) {
            if ("-".equals(value(document.get("documentTypeName")))) {
                typeName = value(type.get("name")).toLowerCase(Locale.ROOT);
            }
            if ("-".equals(value(document.get("documentTypeCode")))) {
                typeCode = value(type.get("code")).toLowerCase(Locale.ROOT);
            }
        }

        return typeName.contains("signature") || typeCode.contains("signature");
    }

    private boolean isImageFile(String filePath) {
        String lower = filePath.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png")
                || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg")
                || lower.endsWith(".gif")
                || lower.endsWith(".webp");
    }

    private Path resolveExistingDocumentPath(String relativeFilePath) {
        if (relativeFilePath == null || relativeFilePath.isBlank()) {
            return null;
        }

        String normalizedPath = relativeFilePath.replace("\\", "/");

        if (normalizedPath.startsWith("/")) {
            Path absolute = Paths.get(normalizedPath).normalize();
            if (Files.exists(absolute) && Files.isReadable(absolute)) {
                return absolute;
            }
        }

        for (Path root : getCandidateUploadRoots()) {
            Path candidate = root.resolve(normalizedPath).normalize();
            if (Files.exists(candidate) && Files.isReadable(candidate)) {
                return candidate;
            }
        }

        return null;
    }

    private List<Path> getCandidateUploadRoots() {
        List<Path> roots = new ArrayList<>();

        roots.add(Paths.get(
                System.getProperty("user.home"),
                "Documents",
                "uploads",
                "documents"));

        if (configuredUploadRoot != null && !configuredUploadRoot.isBlank()) {
            roots.add(Paths.get(configuredUploadRoot).normalize());
        }

        if (uploadDir != null && !uploadDir.isBlank()) {
            roots.add(Paths.get(uploadDir).toAbsolutePath().normalize());
        }

        roots.add(Paths.get("uploads").toAbsolutePath().normalize());

        return roots.stream().distinct().toList();
    }

    private String buildAttachmentEntryName(DogBreederApplicationDocument document, int index, Set<String> usedNames) {
        String typePrefix = document.getDocumentType() != null && document.getDocumentType().getName() != null
                ? sanitizeFileName(document.getDocumentType().getName())
                : "document";

        String originalName = document.getFileName() != null && !document.getFileName().isBlank()
                ? document.getFileName()
                : Paths.get(document.getFilePath()).getFileName().toString();

        String entryName = typePrefix + "_" + index + "_" + sanitizeFileName(originalName);
        String key = entryName.toLowerCase(Locale.ROOT);
        int duplicate = 1;

        while (usedNames.contains(key)) {
            entryName = typePrefix + "_" + index + "_" + duplicate + "_" + sanitizeFileName(originalName);
            key = entryName.toLowerCase(Locale.ROOT);
            duplicate++;
        }

        usedNames.add(key);
        return entryName;
    }

    private String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) {
            return "file";
        }
        return name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    }

    private String formatAddress(Map<String, Object> data) {
        return value(data.get("addressLine1")) + ", "
                + value(data.get("addressLine2")) + ", "
                + value(data.get("city")) + " - "
                + value(data.get("pincode"));
    }

    private List<Map<String, Object>> extractList(Object obj) {
        if (obj == null) return new ArrayList<>();
        try {
            return objectMapper.convertValue(obj, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private Map<String, Object> extractMap(Object obj) {
        if (obj == null) return new HashMap<>();
        if (obj instanceof Map<?, ?> map) {
            Map<String, Object> result = new HashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        try {
            return objectMapper.convertValue(obj, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    private void addCenter(Document document, String text, Font font) throws Exception {
        Paragraph paragraph = new Paragraph(text, font);
        paragraph.setAlignment(Element.ALIGN_CENTER);
        paragraph.setSpacingAfter(5);
        document.add(paragraph);
    }

    private void addText(Document document, String text, Font font) throws Exception {
        Paragraph paragraph = new Paragraph(text, font);
        paragraph.setSpacingAfter(6);
        document.add(paragraph);
    }

    private void addBlank(Document document) throws Exception {
        document.add(new Paragraph(" "));
    }

    private void addQuestion(Document document, String question, String answer) throws Exception {
        Paragraph questionParagraph = new Paragraph(question, BOLD_FONT);
        questionParagraph.setSpacingBefore(4);
        questionParagraph.setSpacingAfter(2);
        document.add(questionParagraph);

        Paragraph answerParagraph = new Paragraph(value(answer), NORMAL_FONT);
        answerParagraph.setSpacingAfter(8);
        document.add(answerParagraph);
    }

    private String value(Object obj) {
        if (obj == null) return "-";
        String str = obj.toString().trim();
        return str.isEmpty() ? "-" : str;
    }

    private PdfPCell headerCell(String text) {
        PdfPCell cell = new PdfPCell(new Paragraph(text, BOLD_FONT));
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        cell.setPadding(5);
        return cell;
    }

    private PdfPCell normalCell(String text) {
        PdfPCell cell = new PdfPCell(new Paragraph(value(text), NORMAL_FONT));
        cell.setPadding(5);
        return cell;
    }
}