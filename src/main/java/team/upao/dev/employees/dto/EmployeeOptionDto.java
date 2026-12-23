package team.upao.dev.employees.dto;

import team.upao.dev.jobs.enums.JobEnum;

/** Datos mínimos para elegir un empleado, sin sueldo ni teléfono. */
public record EmployeeOptionDto(Long id, String name, String lastname, JobEnum jobName) {}
