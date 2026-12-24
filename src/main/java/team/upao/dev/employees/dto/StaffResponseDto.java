package team.upao.dev.employees.dto;

import team.upao.dev.employees.model.EmployeeModel;
import team.upao.dev.users.enums.UserRole;
import team.upao.dev.users.model.UserModel;

import java.time.Instant;

public record StaffResponseDto(
        Long id, String name, String lastname, String phone,
        String username, String email, UserRole role, Boolean active, Instant lastLogin) {

    public static StaffResponseDto from(EmployeeModel employee) {
        UserModel user = employee.getUser();
        return new StaffResponseDto(
                employee.getId(), employee.getName(), employee.getLastname(), employee.getPhone(),
                user.getUsername(), user.getEmail(), user.getRole(), user.getIsActive(), user.getLastLogin());
    }
}
