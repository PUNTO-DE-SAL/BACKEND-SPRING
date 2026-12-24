package team.upao.dev.employees.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import team.upao.dev.employees.dto.StaffRequestDto;
import team.upao.dev.employees.dto.StaffResponseDto;
import team.upao.dev.employees.service.StaffService;

import java.util.List;

/** Cuentas del equipo: la persona, su puesto y su acceso al sistema. */
@PreAuthorize("hasRole('ADMINISTRADOR')")
@RestController
@RequestMapping("/staff")
@RequiredArgsConstructor
public class StaffController {
    private final StaffService staffService;

    @GetMapping
    public List<StaffResponseDto> findAll() {
        return staffService.findAll();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StaffResponseDto create(@RequestBody @Valid StaffRequestDto request) {
        return staffService.create(request);
    }

    @PutMapping("/{id}")
    public StaffResponseDto update(@PathVariable Long id, @RequestBody @Valid StaffRequestDto request,
                                   Authentication authentication) {
        return staffService.update(id, request, authentication.getName());
    }
}
