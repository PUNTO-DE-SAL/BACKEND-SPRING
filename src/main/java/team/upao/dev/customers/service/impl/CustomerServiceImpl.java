package team.upao.dev.customers.service.impl;

import org.springframework.data.domain.Limit;
import team.upao.dev.common.utils.SearchText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import team.upao.dev.customers.dto.CustomerRequestRequestDto;
import team.upao.dev.customers.dto.CustomerResponseDto;
import team.upao.dev.customers.enums.DocumentType;
import team.upao.dev.customers.mapper.CustomerMapper;
import team.upao.dev.customers.model.CustomerModel;
import team.upao.dev.customers.repository.ICustomerRepository;
import team.upao.dev.customers.service.CustomerService;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.exceptions.ResourceNotFoundException;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerServiceImpl implements CustomerService {
    private static final Limit MAX_RESULTS = Limit.of(50);
    private final ICustomerRepository customerRepository;
    private final CustomerMapper customerMapper;

    private DocumentType choiceDocumentType(String documentNumber) {
        if (documentNumber.length() == 8) {
            return DocumentType.DNI;
        } else if (documentNumber.length() == 11) {
            return DocumentType.RUC;
        } else {
            throw new IllegalArgumentException("Invalid document number length");
        }
    }

    @Override
    public CustomerResponseDto create(CustomerRequestRequestDto clientRequestDto) {
        CustomerModel customerModel = customerMapper.toModel(clientRequestDto);

        if (customerModel.getDocumentNumber() != null && !customerModel.getDocumentNumber().isBlank()) {
            customerModel.setDocumentType(this.choiceDocumentType(customerModel.getDocumentNumber()));
        }

        log.info("Creating customer: {}", customerModel);

        return customerMapper.toDto(customerRepository.save(customerModel));
    }

    @Override
    public PaginationResponseDto<CustomerResponseDto> findAll(PaginationRequestDto requestDto) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<CustomerModel> entities = customerRepository.findAll(pageable);
        final List<CustomerResponseDto> entitiesDto = customerMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
                entitiesDto,
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    public CustomerResponseDto findById(Long id) {
        CustomerModel client = this.customerRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with id: " + id));
        return customerMapper.toDto(client);
    }

    @Override
    public CustomerModel findModelById(Long id) {
        return this.customerRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with id: " + id));
    }

    @Override
    public CustomerModel findModelByCustomerIdInPayment(Long id) {
        return this.customerRepository
                .findByOrderIdInPaymentModel(id)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with id in payment: " + id));
    }

    @Override
    public CustomerResponseDto update(Long id, CustomerRequestRequestDto clientRequestDto) {
        CustomerModel client = this.findModelById(id);

        client.setName(clientRequestDto.getName());
        client.setLastname(clientRequestDto.getLastname());
        client.setEmail(clientRequestDto.getEmail());
        client.setPhone(clientRequestDto.getPhone());

        if (clientRequestDto.getDocumentNumber() != null && !clientRequestDto.getDocumentNumber().isBlank()) {
            client.setDocumentNumber(clientRequestDto.getDocumentNumber());
            client.setDocumentType(this.choiceDocumentType(clientRequestDto.getDocumentNumber()));
        }
        if (clientRequestDto.getDepartment() != null) client.setDepartament(clientRequestDto.getDepartment());
        if (clientRequestDto.getProvince() != null)   client.setProvince(clientRequestDto.getProvince());
        if (clientRequestDto.getDistrict() != null)   client.setDistrict(clientRequestDto.getDistrict());
        if (clientRequestDto.getCompleteAddress() != null) client.setCompleteAddress(clientRequestDto.getCompleteAddress());

        return customerMapper.toDto(customerRepository.save(client));
    }

    @Override
    public CustomerResponseDto partialUpdate(Long aLong, CustomerResponseDto dto) {
        return null;
    }

    @Override
    public String delete(Long id) {
        CustomerModel customer = findModelById(id);
        try {
            customerRepository.delete(customer);
            customerRepository.flush();
            return "Client with id " + id + " deleted successfully";
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El cliente tiene registros asociados y no puede eliminarse");
        }
    }

    @Override
    public CustomerResponseDto findByEmail(String email) {
        CustomerModel client = customerRepository
                .findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with email: " + email));

        return customerMapper.toDto(client);
    }

    @Override
    public CustomerResponseDto findByPhone(String phone) {
        CustomerModel client = customerRepository
                .findByPhone(phone)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found with phone: " + phone));

        return customerMapper.toDto(client);
    }

    @Override
    public List<CustomerResponseDto> findByDocument(String document) {
        return customerMapper.toDto(customerRepository.findByDocumentNumberContaining(document, MAX_RESULTS));
    }

    @Override
    public List<CustomerResponseDto> search(String text) {
        return customerMapper.toDto(customerRepository.search(SearchText.contains(text), MAX_RESULTS));
    }
}
