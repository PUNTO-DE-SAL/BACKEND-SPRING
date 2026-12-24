package team.upao.dev.shifts.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import team.upao.dev.employees.model.EmployeeModel;
import team.upao.dev.shifts.enums.ShiftStatus;

import java.math.BigDecimal;
import java.time.Instant;

@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
@Entity
@Table(name = "cash_shift", indexes = {
        @Index(name = "idx_cash_shift_employee_id", columnList = "employee_id"),
        @Index(name = "idx_cash_shift_status",      columnList = "status"),
        @Index(name = "idx_cash_shift_opened_at",   columnList = "opened_at")
})
public class ShiftModel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "employee_id", nullable = false)
    private EmployeeModel employee;

    @Column(nullable = false)
    private Instant openedAt;

    private Instant closedAt;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal initialAmount;

    @Column(precision = 10, scale = 2)
    private BigDecimal finalAmount;

    @Column(precision = 10, scale = 2)
    private BigDecimal expectedAmount;

    @Column(precision = 10, scale = 2)
    private BigDecimal difference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ShiftStatus status;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @CreationTimestamp
    @Column(updatable = false)
    private Instant createdAt;
}
