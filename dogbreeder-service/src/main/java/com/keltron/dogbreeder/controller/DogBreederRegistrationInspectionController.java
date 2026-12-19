package com.keltron.dogbreeder.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;

import com.keltron.dogbreeder.dto.DogBreederRegistrationInspectionDto;
import com.keltron.dogbreeder.entity.DogBreederRegistrationInspection;
import com.keltron.dogbreeder.services.impl.DogBreederRegistrationInspectionServiceImpl;
import com.keltron.utility.ResponseBuilder;
import com.keltron.utility.requests.Request;
import com.keltron.utility.responses.AbstractResponse;
import com.keltron.utility.web.controller.abs.AbstractController;

import jakarta.validation.Valid;

@RestController
@RequestMapping("dogbreeder/auth/registration-inspection")
public class DogBreederRegistrationInspectionController extends AbstractController {

    @Autowired
    private DogBreederRegistrationInspectionServiceImpl serviceImpl;

    private boolean isOfficerOrAdmin() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return false;
        return auth.getAuthorities().stream().anyMatch(a -> {
            String r = a.getAuthority().toUpperCase();
            return r.contains("ADMIN") || r.contains("OFFICER") || r.contains("CVO");
        });
    }

    /**
     * Save Inspection Schedule
     */
    @PostMapping("/save")
    public ResponseEntity<AbstractResponse> save(
            @Valid @RequestBody Request<DogBreederRegistrationInspectionDto> request) {

        if (!(request.isValid()
                && request.getPayLoad().isValid(HttpMethod.POST))) {

            return new ResponseBuilder()
                    .withError(
                            HttpStatus.BAD_REQUEST,
                            request.getPayLoad().getErrors())
                    .build();
        }

        return new ResponseBuilder()
                .withData(
                        serviceImpl.save(
                                request.getPayLoad())
                                .toDTO())
                .build();
    }

    /**
     * Update Inspection
     */
    @PatchMapping("/save")
    public ResponseEntity<AbstractResponse> update(
            @Valid @RequestBody Request<DogBreederRegistrationInspectionDto> request) {

        if (!(request.isValid()
                && request.getPayLoad().isValid(HttpMethod.PATCH))) {

            return new ResponseBuilder()
                    .withError(
                            HttpStatus.BAD_REQUEST,
                            request.getPayLoad().getErrors())
                    .build();
        }

        return new ResponseBuilder()
                .withData(
                        serviceImpl.update(
                                request.getPayLoad().getId(),
                                request.getPayLoad())
                                .toDTO())
                .build();
    }

    /**
     * Get Inspection By Id
     */
    @GetMapping("/view/{id}")
    public ResponseEntity<AbstractResponse> view(
            @PathVariable Long id) {
        DogBreederRegistrationInspection inspection = serviceImpl.get(id);
        DogBreederRegistrationInspectionDto dto = inspection != null ? inspection.toDTO() : null;
        if (dto != null && !isOfficerOrAdmin() && !Boolean.TRUE.equals(dto.getInspectionDateVisible())) {
            dto.setInspectionDate(null);
        }
        return new ResponseBuilder()
                .withData(dto)
                .build();
    }

    /**
     * Get Inspection By Application Id
     */
    @GetMapping("/application/{applicationId}")
    public ResponseEntity<AbstractResponse> getByApplication(
            @PathVariable Long applicationId) {
        DogBreederRegistrationInspection inspection = serviceImpl.getByApplication(applicationId);
        DogBreederRegistrationInspectionDto dto = inspection != null ? inspection.toDTO() : null;
        if (dto != null && !isOfficerOrAdmin() && !Boolean.TRUE.equals(dto.getInspectionDateVisible())) {
            dto.setInspectionDate(null);
        }
        return new ResponseBuilder()
                .withData(dto)
                .build();
    }

    /**
     * Toggle Inspection Date Visibility
     */
    @PatchMapping("/toggle-visibility/{applicationId}")
    public ResponseEntity<AbstractResponse> toggleVisibility(
            @PathVariable Long applicationId,
            @RequestParam(name = "visible", required = false) Boolean visible) {

        return new ResponseBuilder()
                .withData(
                        serviceImpl.toggleVisibility(
                                applicationId,
                                visible)
                                .toDTO())
                .build();
    }

    /**
     * List All Inspections
     */
    @GetMapping("/list")
    public ResponseEntity<AbstractResponse> list() {

        return new ResponseBuilder()
                .withData(
                        serviceImpl.getAll())
                .build();
    }

    /**
     * Delete Inspection
     */
    @DeleteMapping("/delete/{id}")
    public ResponseEntity<AbstractResponse> delete(
            @PathVariable Long id) {

        return new ResponseBuilder()
                .withData(
                        serviceImpl.delete(id))
                .build();
    }

    /**
     * Upload Inspection Report
     */
    @GetMapping("/report/{applicationId}")
    public ResponseEntity<Resource> viewInspectionReport(
            @PathVariable Long applicationId) throws IOException {

        return serviceImpl.viewInspectionReport(applicationId);
    }

    @PostMapping("/upload-report")
    public ResponseEntity<AbstractResponse> uploadInspectionReport(
            @RequestParam("applicationId") Long applicationId,
            @RequestParam("reportFile") MultipartFile reportFile,
            @RequestParam("remarks") String remarks,
            @RequestParam("recommendation") String recommendation) {

        return new ResponseBuilder()
                .withData(
                        serviceImpl.uploadInspectionReport(
                                applicationId,
                                reportFile,
                                remarks,
                                recommendation)
                                .toDTO())
                .build();
    }

}