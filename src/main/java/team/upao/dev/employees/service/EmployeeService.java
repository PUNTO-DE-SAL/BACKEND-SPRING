package team.upao.dev.employees.service;

import java.util.Optional;
import team.upao.dev.employees.dto.EmployeeOptionDto;
import java.util.List;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.employees.dto.EmployeeRequestDto;
import team.upao.dev.employees.model.EmployeeModel;

public interface EmployeeService {
    EmployeeRequestDto create(EmployeeRequestDto employee);
    PaginationResponseDto<EmployeeRequestDto> findAll(PaginationRequestDto requestDto);
    List<EmployeeOptionDto> findOptions();
    EmployeeRequestDto findById(Long id);
    EmployeeModel findModelById(Long id);
    Optional<EmployeeModel> findModelByUserId(Long userId);
    EmployeeRequestDto update(Long id, EmployeeRequestDto employee);
    String delete(Long id);
}
