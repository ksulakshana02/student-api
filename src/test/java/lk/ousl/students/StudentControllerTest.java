package lk.ousl.students;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(StudentController.class)
class StudentControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private StudentRepository repository;

    private Student sample() {
        Student s = new Student("Kamal Perera", "kamal@example.com", "Cloud Computing");
        s.setId(1L);
        return s;
    }

    @Test
    void listsStudents() throws Exception {
        when(repository.findAll()).thenReturn(List.of(sample()));
        mvc.perform(get("/api/students"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].email").value("kamal@example.com"));
    }

    @Test
    void returns404WhenMissing() throws Exception {
        when(repository.findById(99L)).thenReturn(Optional.empty());
        mvc.perform(get("/api/students/99")).andExpect(status().isNotFound());
    }

    @Test
    void findsById() throws Exception {
        when(repository.findById(1L)).thenReturn(Optional.of(sample()));
        mvc.perform(get("/api/students/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Kamal Perera"));
    }

    @Test
    void createsStudent() throws Exception {
        when(repository.save(any(Student.class))).thenReturn(sample());
        mvc.perform(post("/api/students")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Kamal Perera\",\"email\":\"kamal@example.com\",\"course\":\"Cloud Computing\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(1));
    }

    @Test
    void rejectsInvalidEmail() throws Exception {
        mvc.perform(post("/api/students")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"X\",\"email\":\"not-an-email\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void updatesStudent() throws Exception {
        when(repository.findById(1L)).thenReturn(Optional.of(sample()));
        when(repository.save(any(Student.class))).thenAnswer(inv -> inv.getArgument(0));
        mvc.perform(put("/api/students/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Kamal P\",\"email\":\"kamal@example.com\",\"course\":\"DevOps\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.course").value("DevOps"));
    }

    @Test
    void updateReturns404WhenMissing() throws Exception {
        when(repository.findById(5L)).thenReturn(Optional.empty());
        mvc.perform(put("/api/students/5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"A\",\"email\":\"a@example.com\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void deletesStudent() throws Exception {
        when(repository.existsById(1L)).thenReturn(true);
        mvc.perform(delete("/api/students/1")).andExpect(status().isNoContent());
    }

    @Test
    void deleteReturns404WhenMissing() throws Exception {
        when(repository.existsById(2L)).thenReturn(false);
        mvc.perform(delete("/api/students/2")).andExpect(status().isNotFound());
    }
}
