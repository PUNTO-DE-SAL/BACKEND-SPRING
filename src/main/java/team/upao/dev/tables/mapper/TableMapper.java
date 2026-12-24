package team.upao.dev.tables.mapper;

import org.springframework.stereotype.Component;
import team.upao.dev.tables.dto.TableDto;
import team.upao.dev.tables.model.TableModel;

@Component
public class TableMapper {
    public TableModel toEntity(TableDto dto) {
        return TableModel.builder()
                .number(dto.getNumber())
                .capacity(dto.getCapacity())
                .floor(dto.getFloor())
                .build();
    }
}
