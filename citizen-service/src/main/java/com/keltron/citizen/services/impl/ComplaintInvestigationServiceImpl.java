package com.keltron.citizen.services.impl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.keltron.citizen.dto.ComplaintInvestigationDto;
import com.keltron.citizen.entity.ComplaintInvestigation;
import com.keltron.citizen.entity.ComplaintRegistration;
import com.keltron.citizen.repository.CitizenApplicationStatusMasterRepository;
import com.keltron.citizen.repository.ComplaintInvestigationRepository;
import com.keltron.citizen.repository.ComplaintRegistrationRepository;
import com.keltron.utility.constants.GrievanceApplicationStatus;
import com.keltron.utility.jpa.entity.ApplicationStatusMaster;
import com.keltron.utility.manage.service.abs.AbstractJpaService;

@Service
public class ComplaintInvestigationServiceImpl
        extends AbstractJpaService<
                ComplaintInvestigationDto,
                Long,
                ComplaintInvestigationRepository,
                ComplaintInvestigation> {

    @Autowired
    private ComplaintRegistrationRepository complaintRepository;

    @Autowired
    private CitizenApplicationStatusMasterRepository statusRepository;

    @Autowired
    private ComplaintRegistrationStatusHistoryServiceImpl historyService;

    @Autowired
    private ComplaintRegistrationServiceImpl complaintRegistrationService;

    private static final long MAX_REPORT_BYTES = 10L * 1024L * 1024L;

    private static final Set<String> ALLOWED_REPORT_EXTENSIONS = Set.of(
            "pdf",
            "png",
            "jpg",
            "jpeg",
            "doc",
            "docx"
    );

    /**
     * Schedules or updates the inspection for a forwarded complaint.
     *
     * @param complaintId complaint registration id
     * @param investigationDate date of the inspection
     * @param investigationRemarks remarks for the officer
     * @return saved investigation details
     */
    @Transactional
    public ComplaintInvestigationDto scheduleInvestigation(
            Long complaintId,
            LocalDate investigationDate,
            String investigationRemarks) {

        if (investigationDate == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Inspection date is required");
        }

        ComplaintRegistration complaint =
                complaintRepository.findById(complaintId)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Complaint not found"));

        requireStatus(
                complaint,
                GrievanceApplicationStatus.FORWARDED_TO_CVO.name(),
                GrievanceApplicationStatus.UNDER_REVIEW.name(),
                GrievanceApplicationStatus.INVESTIGATION_SCHEDULED.name(),
                GrievanceApplicationStatus.INSPECTION_SCHEDULED.name());

        ComplaintInvestigation investigation =
                repository.findByComplaint_Id(complaintId)
                        .orElseGet(ComplaintInvestigation::new);

        investigation.setComplaint(complaint);

        investigation.setInvestigationDate(
                investigationDate);

        investigation.setInvestigationRemarks(
                investigationRemarks);

        ComplaintInvestigation savedInvestigation =
                repository.save(investigation);

        // Get current status before changing it
        ApplicationStatusMaster fromStatus =
                complaint.getStatus();

        ApplicationStatusMaster status =
                statusRepository.findByStatusCode(
                        GrievanceApplicationStatus
                                .INVESTIGATION_SCHEDULED
                                .name())
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Status INVESTIGATION_SCHEDULED not found"));

        complaint.setStatus(status);

        complaintRepository.save(complaint);

        // Save status history
        historyService.logStatusChange(
                complaint.getId(),
                fromStatus != null
                        ? fromStatus.getStatusCode()
                        : null,
                status.getStatusCode(),
                null,
                investigationRemarks,
                status.getStatusCode());

        return savedInvestigation.toDTO();
    }

    /**
     * Stores the investigation report and marks the complaint ready to send.
     *
     * @param complaintId complaint registration id
     * @param reportFile report file
     * @param remarks officer remarks
     * @param recommendation optional recommendation text
     * @return saved investigation details
     * @throws IOException when the file cannot be stored
     */
    @Transactional
    public ComplaintInvestigationDto uploadInvestigationReport(
            Long complaintId,
            MultipartFile reportFile,
            String remarks,
            String recommendation)
            throws IOException {

        // -----------------------------------------------------
        // 1. Find investigation using complaint ID
        // -----------------------------------------------------

        ComplaintInvestigation investigation =
                repository.findByComplaint_Id(complaintId)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Investigation not found"));

        requireStatus(
                investigation.getComplaint(),
                GrievanceApplicationStatus.INVESTIGATION_SCHEDULED.name(),
                GrievanceApplicationStatus.INSPECTION_SCHEDULED.name(),
                GrievanceApplicationStatus.ACTION_TAKEN.name());

        // -----------------------------------------------------
        // 2. Validate file
        // -----------------------------------------------------

        validateReportFile(reportFile);

        // -----------------------------------------------------
        // 3. Create upload directory
        // -----------------------------------------------------

        Path uploadPath =
                Paths.get(
                        System.getProperty("user.home"),
                        "Documents",
                        "uploads",
                        "documents",
                        "complaints",
                        complaintId.toString(),
                        "investigation");

        if (!Files.exists(uploadPath)) {
            Files.createDirectories(uploadPath);
        }

        // -----------------------------------------------------
        // 4. Get original file name
        // -----------------------------------------------------

        String originalFileName =
                reportFile.getOriginalFilename();

        if (originalFileName == null
                || originalFileName.isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid report file name");
        }

        // Prevent path information from the client
        // from becoming part of the destination path.
        String fileName =
                Paths.get(originalFileName)
                        .getFileName()
                        .toString();

        // -----------------------------------------------------
        // 5. Physical file destination
        // -----------------------------------------------------

        Path destination =
                uploadPath.resolve(fileName);

        Files.copy(
                reportFile.getInputStream(),
                destination,
                StandardCopyOption.REPLACE_EXISTING);

        // -----------------------------------------------------
        // 6. Save relative path in database
        // -----------------------------------------------------

        investigation.setInvestigationReportPath(
                "complaints/"
                        + complaintId
                        + "/investigation/"
                        + fileName);

        // -----------------------------------------------------
        // 7. Save report remarks
        // -----------------------------------------------------

        investigation.setReportRemarks(
                remarks);

        // -----------------------------------------------------
        // 8. Save recommendation
        // -----------------------------------------------------

        investigation.setRecommendation(
                recommendation);

        // -----------------------------------------------------
        // 9. Report is stored. Admin approval happens after send.
        // -----------------------------------------------------

        String statusCode =
                GrievanceApplicationStatus.ACTION_TAKEN.name();

        ApplicationStatusMaster status =
                statusRepository.findByStatusCode(statusCode)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Status " + statusCode + " not found"));

        ComplaintRegistration complaint =
                investigation.getComplaint();

        // Get current status before changing it
        ApplicationStatusMaster fromStatus =
                complaint.getStatus();

        complaint.setStatus(status);

        complaintRepository.save(complaint);

        // Save status history
        historyService.logStatusChange(
                complaint.getId(),
                fromStatus != null
                        ? fromStatus.getStatusCode()
                        : null,
                status.getStatusCode(),
                null,
                remarks,
                recommendation);

        // -----------------------------------------------------
        // 10. Save investigation
        // -----------------------------------------------------

        ComplaintInvestigation savedInvestigation =
                repository.save(investigation);

        return savedInvestigation.toDTO();
    }

    /**
     * Sends the uploaded investigation report to the admin for approval.
     *
     * @param complaintId complaint registration id
     * @return updated investigation details
     */
    @Transactional
    public ComplaintInvestigationDto sendToAdmin(Long complaintId) {

        ComplaintInvestigation investigation =
                repository.findByComplaint_Id(complaintId)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Upload the investigation report before sending"));

        if (investigation.getInvestigationReportPath() == null
                || investigation.getInvestigationReportPath().isBlank()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Upload the investigation report before sending");
        }

        ComplaintRegistration complaint =
                investigation.getComplaint();

        requireStatus(
                complaint,
                GrievanceApplicationStatus.ACTION_TAKEN.name());

        ApplicationStatusMaster fromStatus =
                complaint.getStatus();

        ApplicationStatusMaster toStatus =
                statusRepository.findByStatusCode(
                        GrievanceApplicationStatus.VERIFIED_BY_CVO.name())
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Status VERIFIED_BY_CVO not found"));

        complaint.setStatus(toStatus);
        complaintRepository.save(complaint);

        historyService.logStatusChange(
                complaint.getId(),
                fromStatus != null
                        ? fromStatus.getStatusCode()
                        : null,
                toStatus.getStatusCode(),
                null,
                investigation.getReportRemarks(),
                toStatus.getStatusCode());

        return investigation.toDTO();
    }

    /**
     * Rejects a complaint whose current status is not in the allowed set.
     *
     * @param complaint complaint registration
     * @param allowedStatusCodes statuses that may continue
     */
    private void requireStatus(
            ComplaintRegistration complaint,
            String... allowedStatusCodes) {

        String current = complaint.getStatus() == null
                ? ""
                : complaint.getStatus().getStatusCode();

        for (String allowedStatusCode : allowedStatusCodes) {
            if (allowedStatusCode.equalsIgnoreCase(current)) {
                return;
            }
        }

        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "This action is not allowed for the current complaint status");
    }

    /**
     * Checks that the report is a supported document and within the size limit.
     *
     * @param reportFile uploaded report
     */
    private void validateReportFile(MultipartFile reportFile) {

        if (reportFile == null || reportFile.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Investigation report file is required");
        }

        if (reportFile.getSize() > MAX_REPORT_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Investigation report must be 10 MB or smaller");
        }

        String originalFileName = reportFile.getOriginalFilename();
        String fileName = originalFileName == null
                ? ""
                : Paths.get(originalFileName).getFileName().toString();
        int dotIndex = fileName.lastIndexOf('.');
        String extension = dotIndex < 0
                ? ""
                : fileName.substring(dotIndex + 1).toLowerCase(Locale.ROOT);

        if (!ALLOWED_REPORT_EXTENSIONS.contains(extension)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Report must be a PDF, image, or Word document");
        }
    }

    // =========================================================
    // VIEW
    // =========================================================

    @Transactional(readOnly = true)
    public ComplaintInvestigationDto getInvestigation(
            Long id) {

        ComplaintInvestigation investigation =
                repository.findById(id)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Investigation not found"));

        return investigation.toDTO();
    }

    // =========================================================
    // VIEW BY COMPLAINT
    // =========================================================

    @Transactional(readOnly = true)
    public ComplaintInvestigationDto getByComplaint(
            Long complaintId) {

        complaintRegistrationService.assertCitizenOwnsComplaint(complaintId);

        ComplaintInvestigation investigation =
                repository.findByComplaint_Id(complaintId)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Investigation not found"));

        return investigation.toDTO();
    }

    // =========================================================
    // LIST
    // =========================================================

    @Transactional(readOnly = true)
    public List<ComplaintInvestigationDto> getInvestigations() {

        return repository.findAll()
                .stream()
                .map(ComplaintInvestigation::toDTO)
                .toList();
    }

    // =========================================================
    // DELETE
    // =========================================================

    @Transactional
    public Boolean deleteInvestigation(Long id) {

        ComplaintInvestigation investigation =
                repository.findById(id)
                        .orElseThrow(() ->
                                new ResponseStatusException(
                                        HttpStatus.NOT_FOUND,
                                        "Investigation not found"));

        repository.delete(investigation);

        return true;
    }
}