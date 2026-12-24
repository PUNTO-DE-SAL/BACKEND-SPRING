package team.upao.dev.employees.repository;

import org.springframework.data.jpa.repository.Query;
import team.upao.dev.employees.dto.EmployeeOptionDto;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import team.upao.dev.employees.model.EmployeeModel;

import java.util.Optional;

@Repository
public interface IEmployeeRepository extends JpaRepository<EmployeeModel, Long> {
    Optional<EmployeeModel> findFirstByUser_Id(Long userId);

    @Query("""
            SELECT new team.upao.dev.employees.dto.EmployeeOptionDto(e.id, e.name, e.lastname, j.title)
            FROM EmployeeModel e JOIN e.job j JOIN e.user u
            WHERE u.isActive = true
            ORDER BY e.name, e.lastname
            """)
    List<EmployeeOptionDto> findOptions();

    @Query("SELECT e FROM EmployeeModel e JOIN FETCH e.user u ORDER BY u.isActive DESC, e.name, e.lastname")
    List<EmployeeModel> findStaff();
}
